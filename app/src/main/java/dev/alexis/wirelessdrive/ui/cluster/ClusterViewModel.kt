package dev.alexis.wirelessdrive.ui.cluster

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import dev.alexis.wirelessdrive.data.ClusterManager
import dev.alexis.wirelessdrive.data.ClusterApiException
import dev.alexis.wirelessdrive.data.ClusterServer
import dev.alexis.wirelessdrive.data.ClusterServerRequest
import dev.alexis.wirelessdrive.data.GenericResponse
import dev.alexis.wirelessdrive.data.SavedProfileManager
import dev.alexis.wirelessdrive.data.SessionManager
import dev.alexis.wirelessdrive.network.ApiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ClusterUiState(
    val servers: List<ClusterServer> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val message: String? = null
)

class ClusterViewModel(
    private val masterApi: ApiService,
    private val clusterManager: ClusterManager,
    private val sessionManager: SessionManager,
    private val savedProfileManager: SavedProfileManager
) : ViewModel() {
    private val gson = Gson()
    private val _uiState = MutableStateFlow(ClusterUiState())
    val uiState: StateFlow<ClusterUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, message = null)
            }
            try {
                val profile = savedProfileManager.loadProfiles().firstOrNull()
                val servers = clusterManager.refreshStatuses(
                    masterApi,
                    profile?.code,
                    profile?.password
                )
                _uiState.update { it.copy(servers = servers, isLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ClusterApiException) {
                if (sessionManager.handleAuthFailure(e.statusCode)) return@launch
                _uiState.update { it.copy(isLoading = false, errorMessage = e.message) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Não foi possível atualizar os servidores"
                    )
                }
            }
        }
    }

    fun setEnabled(server: ClusterServer, enabled: Boolean) {
        viewModelScope.launch {
            clusterManager.setEnabled(server.id, enabled)
            _uiState.update { state ->
                state.copy(
                    servers = state.servers.map {
                        if (it.id == server.id) it.copy(enabled = enabled) else it
                    }
                )
            }
        }
    }

    fun addServer(name: String, address: String) {
        val trimmedName = name.trim()
        val trimmedAddress = address.trim()
        if (trimmedName.isBlank() || trimmedAddress.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Informe o nome e o endereço do servidor") }
            return
        }
        mutateServer {
            val response = masterApi.addClusterServer(
                ClusterServerRequest(trimmedName, trimmedAddress)
            )
            ensureSuccessful(response.code(), response.isSuccessful, response.errorBody()?.string())
            refreshServerList()
            _uiState.update { it.copy(message = "Servidor adicionado") }
        }
    }

    fun updateServer(server: ClusterServer, name: String, address: String) {
        val trimmedName = name.trim()
        val trimmedAddress = address.trim()
        if (trimmedName.isBlank() || trimmedAddress.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Informe o nome e o endereço do servidor") }
            return
        }
        mutateServer {
            val response = masterApi.updateClusterServer(
                server.id,
                ClusterServerRequest(trimmedName, trimmedAddress)
            )
            ensureSuccessful(response.code(), response.isSuccessful, response.errorBody()?.string())
            refreshServerList()
            _uiState.update { it.copy(message = "Servidor atualizado") }
        }
    }

    fun deleteServer(server: ClusterServer) {
        mutateServer {
            val response = masterApi.deleteClusterServer(server.id)
            ensureSuccessful(response.code(), response.isSuccessful, response.errorBody()?.string())
            clusterManager.removeServer(server.id)
            refreshServerList()
            _uiState.update { it.copy(message = "Servidor excluído") }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null, errorMessage = null) }
    }

    private fun mutateServer(operation: suspend () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null, message = null) }
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ClusterApiException) {
                if (sessionManager.handleAuthFailure(e.statusCode)) return@launch
                _uiState.update {
                    it.copy(isSaving = false, errorMessage = e.message ?: "Falha ao carregar os servidores")
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        errorMessage = e.message ?: "Não foi possível salvar o servidor"
                    )
                }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    private suspend fun refreshServerList() {
        val profile = savedProfileManager.loadProfiles().firstOrNull()
        val response = clusterManager.refreshStatuses(
            masterApi,
            profile?.code,
            profile?.password
        )
        _uiState.update { it.copy(servers = response) }
    }

    private suspend fun ensureSuccessful(code: Int, successful: Boolean, rawError: String?) {
        if (successful) return
        if (sessionManager.handleAuthFailure(code)) {
            throw CancellationException("Sessão expirada")
        }
        val apiError = try {
            gson.fromJson(rawError, GenericResponse::class.java)?.error
                ?: gson.fromJson(rawError, GenericResponse::class.java)?.message
        } catch (_: Exception) {
            null
        }
        throw IllegalStateException(apiError ?: "Erro HTTP $code")
    }
}
