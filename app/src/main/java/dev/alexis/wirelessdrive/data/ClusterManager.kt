package dev.alexis.wirelessdrive.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import dev.alexis.wirelessdrive.network.ApiService
import dev.alexis.wirelessdrive.network.RetrofitClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first

private val Context.clusterDataStore by preferencesDataStore(name = "cluster_servers")

data class ClusterServer(
    val id: String,
    val name: String,
    val address: String,
    val token: String? = null,
    val enabled: Boolean = true,
    val status: String = "unknown",
    val diskUsage: DiskUsageResponse? = null
)

class ClusterApiException(val statusCode: Int) :
    IllegalStateException("Falha ao carregar os servidores (HTTP $statusCode)")

class ClusterManager(private val context: Context) {
    private val gson = Gson()
    private val serversKey = stringPreferencesKey("servers_json")

    suspend fun loadServers(): List<ClusterServer> = loadServersInternal()

    suspend fun getEnabledServers(): List<ClusterServer> =
        loadServersInternal().filter { it.enabled && !it.token.isNullOrBlank() }

    suspend fun getServer(id: String): ClusterServer? =
        loadServersInternal().firstOrNull { it.id == id }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        updateServers { servers ->
            servers.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
    }

    suspend fun setStatus(id: String, status: String) {
        updateServers { servers ->
            servers.map {
                if (it.id == id) it.copy(
                    status = status,
                    diskUsage = if (status == "online") it.diskUsage else null
                ) else it
            }
        }
    }

    suspend fun saveServer(server: ClusterServer) {
        updateServers { servers ->
            val existing = servers.firstOrNull { it.id == server.id }
            val saved = if (existing != null && existing.address == server.address) {
                server.copy(token = existing.token, enabled = existing.enabled)
            } else {
                server
            }
            servers.filterNot { it.id == server.id } + saved
        }
    }

    suspend fun removeServer(id: String) {
        updateServers { servers -> servers.filterNot { it.id == id } }
    }

    suspend fun clear() {
        context.clusterDataStore.edit { preferences -> preferences.remove(serversKey) }
    }

    suspend fun synchronize(
        masterApi: ApiService,
        code: String? = null,
        password: String? = null,
        register: Boolean = false
    ): List<ClusterServer> {
        val response = masterApi.getClusterServers()
        if (!response.isSuccessful) {
            throw ClusterApiException(response.code())
        }
        val remoteServers = response.body()?.servers.orEmpty()
        val current = loadServersInternal()
        val merged = remoteServers.mapNotNull { remote ->
            val address = normalizeAddress(remote.address)
            if (address.isBlank()) return@mapNotNull null
            val existing = current.firstOrNull { it.id == remote.id || it.address == address }
            val sameAddress = existing?.address == address
            ClusterServer(
                id = remote.id,
                name = remote.name?.takeIf { it.isNotBlank() } ?: address,
                address = address,
                token = existing?.token.takeIf { sameAddress },
                enabled = existing?.enabled ?: true,
                status = if (sameAddress) existing?.status ?: "unknown" else "unknown",
                diskUsage = existing?.diskUsage.takeIf { sameAddress }
            )
        }
        saveAll(merged)

        if (code.isNullOrBlank() || password.isNullOrBlank()) return merged

        val connected = merged.map { server ->
            try {
                val api = RetrofitClient.createForNode(server.address, null)
                if (register) {
                    api.register(RegisterRequest(code, code, password))
                }
                val login = api.login(LoginRequest(code, password))
                val token = login.body()?.token?.takeIf { login.isSuccessful && it.isNotBlank() }
                server.copy(
                    token = token,
                    status = if (token == null) "unauthorized" else "online"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                server.copy(token = null, status = "offline")
            }
        }
        saveAll(connected)
        return connected
    }

    suspend fun refreshStatuses(
        masterApi: ApiService,
        code: String? = null,
        password: String? = null
    ): List<ClusterServer> {
        val current = synchronize(masterApi, code, password)
        val refreshed = coroutineScope {
            current.map { server ->
                async {
                    if (server.token.isNullOrBlank()) {
                        server.copy(status = if (server.status == "unknown") "unauthorized" else server.status)
                    } else {
                        try {
                            val response =
                                RetrofitClient.createForNode(server.address, server.token).getDiskUsage()
                            when {
                                response.code() == 401 || response.code() == 403 ->
                                    server.copy(status = "unauthorized", diskUsage = null)
                                else -> server.copy(
                                    status = "online",
                                    diskUsage = response.body().takeIf { response.isSuccessful }
                                )
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            server.copy(status = "offline", diskUsage = null)
                        }
                    }
                }
            }.awaitAll()
        }
        saveAll(refreshed)
        return refreshed
    }

    suspend fun apiFor(serverId: String?, masterApi: ApiService): ApiService {
        if (serverId.isNullOrBlank() || serverId == MASTER_ID) return masterApi
        val server = getServer(serverId)
            ?: throw IllegalStateException("Servidor não encontrado")
        val token = server.token
            ?: throw IllegalStateException("Servidor sem autenticação")
        return RetrofitClient.createForNode(server.address, token)
    }

    suspend fun addressFor(serverId: String?): String? {
        if (serverId.isNullOrBlank() || serverId == MASTER_ID) return null
        return getServer(serverId)?.address
    }

    suspend fun tokenFor(serverId: String?): String? {
        if (serverId.isNullOrBlank() || serverId == MASTER_ID) return null
        return getServer(serverId)?.token
    }

    private suspend fun updateServers(transform: (List<ClusterServer>) -> List<ClusterServer>) {
        saveAll(transform(loadServersInternal()))
    }

    private suspend fun saveAll(servers: List<ClusterServer>) {
        context.clusterDataStore.edit { preferences ->
            preferences[serversKey] = gson.toJson(servers)
        }
    }

    private suspend fun loadServersInternal(): List<ClusterServer> {
        val json = context.clusterDataStore.data.first()[serversKey] ?: return emptyList()
        return try {
            gson.fromJson(json, Array<ClusterServer>::class.java)?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun normalizeAddress(raw: String): String {
        val address = raw.trim().trimEnd('/')
        if (address.isBlank()) return ""
        return if (address.startsWith("http://", true) || address.startsWith("https://", true)) {
            address
        } else {
            "http://$address"
        }
    }

    companion object {
        const val MASTER_ID = "master"
    }
}
