package dev.alexis.wirelessdrive.ui.home

import android.app.Application
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.alexis.wirelessdrive.data.ClusterManager
import dev.alexis.wirelessdrive.data.DiskUsageResponse
import dev.alexis.wirelessdrive.data.GenerateThumbnailResponse
import dev.alexis.wirelessdrive.data.Media
import dev.alexis.wirelessdrive.data.SessionManager
import dev.alexis.wirelessdrive.network.ApiService
import dev.alexis.wirelessdrive.service.BackgroundTaskCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Tipo de operação em lote em andamento, usado para decidir qual ícone/
 * contador exibir na barra superior (ver GalleryScreen).
 */
enum class BatchOperationType {
    GENERATE_THUMBNAIL,
    DOWNLOAD,
    DELETE_THUMBNAIL,
    DELETE_MEDIA
}

/**
 * total == 0 é usado como estado "verificando" (ex: consultando quais
 * thumbnails estão faltando antes de saber quantos itens existem),
 * exibido como spinner indeterminado na UI.
 */
data class BatchProgress(
    val type: BatchOperationType,
    val total: Int,
    val completed: Int
)

data class DiskUsageUi(
    val usedFormatted: String,
    val totalFormatted: String,
    val percent: Int,
    val fraction: Float
)

data class GalleryUiState(
    val medias: List<Media> = emptyList(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val downloadingMedia: Map<String, Float> = emptyMap(),
    val generatingThumbnail: Map<String, Boolean> = emptyMap(),
    val selectedIds: Set<String> = emptySet(),
    val batchProgress: BatchProgress? = null,
    val isRefreshing: Boolean = false,
    val diskUsage: DiskUsageUi? = null
)

class GalleryViewModel(
    private val apiService: ApiService,
    private val sessionManager: SessionManager,
    private val clusterManager: ClusterManager,
    private val application: Application
) : ViewModel() {

    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    fun startSelection(id: String) {
        _uiState.update { it.copy(selectedIds = setOf(id)) }
    }

    fun toggleSelection(id: String) {
        _uiState.update { state ->
            val newSelection = if (id in state.selectedIds) {
                state.selectedIds - id
            } else {
                state.selectedIds + id
            }
            state.copy(selectedIds = newSelection)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedIds = emptySet()) }
    }

    private suspend fun generateThumbnailInternal(
        id: String
    ): Result<GenerateThumbnailResponse> {

        return runCatching {

            _uiState.update {
                it.copy(
                    generatingThumbnail = it.generatingThumbnail + (id to true)
                )
            }

            val response = apiForMedia(id).generateThumbnail(id)

            if (!response.isSuccessful) {
                if (handleMediaAuthFailure(id, response.code())) {
                    throw CancellationException()
                }

                throw Exception("Erro ao gerar thumbnail")
            }

            response.body() ?: throw Exception("Resposta inválida")

        }.also {
            _uiState.update {
                it.copy(
                    generatingThumbnail = it.generatingThumbnail - id
                )
            }
        }
    }

    private suspend fun generateThumbnailsInternal(ids: List<String>) {

        _uiState.update {
            it.copy(
                batchProgress = BatchProgress(
                    BatchOperationType.GENERATE_THUMBNAIL,
                    total = ids.size,
                    completed = 0
                ),
                errorMessage = null
            )
        }

        val failures = AtomicInteger(0)

        coroutineScope {

            ids.map { id ->

                async {

                    val result = generateThumbnailInternal(id)

                    result.onSuccess { response ->

                        _uiState.update { state ->

                            val index = state.medias.indexOfFirst { it.id == id }

                            if (index == -1) return@update state

                            val newList = state.medias.toMutableList()

                            newList[index] = newList[index].copy(
                                thumbnail = response.thumbnail
                            )

                            state.copy(medias = newList)
                        }

                    }.onFailure {
                        failures.incrementAndGet()
                    }

                    _uiState.update { state ->
                        val progress = state.batchProgress
                        state.copy(
                            batchProgress = progress?.copy(completed = progress.completed + 1)
                        )
                    }

                }

            }.awaitAll()

        }

        val idsSet = ids.toSet()

        _uiState.update { state ->
            state.copy(
                batchProgress = null,
                selectedIds = state.selectedIds - idsSet,
                errorMessage = if (failures.get() > 0) {
                    if (ids.size == 1)
                        "Não foi possível gerar o thumbnail"
                    else
                        "Alguns thumbnails não puderam ser gerados"
                } else null
            )
        }
    }

    fun generateThumbnails(ids: List<String>) {
        if (ids.isEmpty()) return

        viewModelScope.launch {
            BackgroundTaskCoordinator.begin(application, "Gerando thumbnails...")
            try {
                generateThumbnailsInternal(ids)
            } finally {
                BackgroundTaskCoordinator.end(application)
                loadDiskUsage()
            }
        }
    }

    fun generateMissingThumbnails() {
        viewModelScope.launch {

            BackgroundTaskCoordinator.begin(application, "Gerando thumbnails...")
            try {

                _uiState.update {
                    it.copy(
                        batchProgress = BatchProgress(
                            BatchOperationType.GENERATE_THUMBNAIL,
                            total = 0,
                            completed = 0
                        ),
                        errorMessage = null
                    )
                }

                try {

                    val response = apiService.getMissingThumbnails()

                    if (!response.isSuccessful) {
                        if (sessionManager.handleAuthFailure(response.code())) {
                            _uiState.update { it.copy(batchProgress = null) }
                            return@launch
                        }

                        _uiState.update {
                            it.copy(
                                batchProgress = null,
                                errorMessage = "Erro ao consultar thumbnails ausentes"
                            )
                        }
                        return@launch
                    }

                    val missingIds = response.body()?.medias.orEmpty().map { it.id }

                    if (missingIds.isEmpty()) {
                        _uiState.update { it.copy(batchProgress = null) }
                        return@launch
                    }

                    generateThumbnailsInternal(missingIds)

                } catch (e: Exception) {

                    _uiState.update {
                        it.copy(
                            batchProgress = null,
                            errorMessage = "Erro ao gerar thumbnails: ${e.message.orEmpty()}"
                        )
                    }

                }

            } finally {
                BackgroundTaskCoordinator.end(application)
                loadDiskUsage()
            }
        }
    }

    private suspend fun deleteThumbnailInternal(id: String): Boolean {
        return try {

            val response = apiForMedia(id).deleteThumbnail(id)

            if (response.isSuccessful) {
                true
            } else {
                if (!handleMediaAuthFailure(id, response.code())) {
                    _uiState.update {
                        it.copy(errorMessage = "Erro ao deletar thumbnail")
                    }
                }
                false
            }

        } catch (e: Exception) {
            _uiState.update {
                it.copy(errorMessage = e.message)
            }
            false
        }
    }

    fun deleteThumbnails(ids: List<String>) {
        if (ids.isEmpty()) return

        viewModelScope.launch {

            BackgroundTaskCoordinator.begin(application, "Excluindo thumbnails...")
            try {

                _uiState.update {
                    it.copy(
                        batchProgress = BatchProgress(
                            BatchOperationType.DELETE_THUMBNAIL,
                            total = ids.size,
                            completed = 0
                        ),
                        errorMessage = null
                    )
                }

                val failures = AtomicInteger(0)

                coroutineScope {
                    ids.map { id ->
                        async {
                            val success = deleteThumbnailInternal(id)
                            if (!success) failures.incrementAndGet()

                            _uiState.update { state ->
                                val progress = state.batchProgress
                                state.copy(
                                    batchProgress = progress?.copy(completed = progress.completed + 1)
                                )
                            }
                        }
                    }.awaitAll()
                }

                loadMediasInternal()

                val idsSet = ids.toSet()

                _uiState.update { state ->
                    state.copy(
                        batchProgress = null,
                        selectedIds = state.selectedIds - idsSet,
                        errorMessage = state.errorMessage ?: if (failures.get() > 0) {
                            if (ids.size == 1)
                                "Não foi possível excluir o thumbnail"
                            else
                                "Alguns thumbnails não puderam ser excluídos"
                        } else null
                    )
                }

            } finally {
                BackgroundTaskCoordinator.end(application)
                loadDiskUsage()
            }
        }
    }

    private suspend fun deleteMediaInternal(id: String): Boolean {
        return try {

            val response = apiForMedia(id).deleteMedia(id)

            if (response.isSuccessful) {
                true
            } else {
                if (!handleMediaAuthFailure(id, response.code())) {
                    _uiState.update {
                        it.copy(errorMessage = "Erro ao deletar arquivo")
                    }
                }
                false
            }

        } catch (e: Exception) {
            _uiState.update {
                it.copy(errorMessage = e.message)
            }
            false
        }
    }

    fun deleteMedias(ids: List<String>) {
        if (ids.isEmpty()) return

        viewModelScope.launch {

            BackgroundTaskCoordinator.begin(application, "Excluindo arquivos...")
            try {

                _uiState.update {
                    it.copy(
                        batchProgress = BatchProgress(
                            BatchOperationType.DELETE_MEDIA,
                            total = ids.size,
                            completed = 0
                        ),
                        errorMessage = null
                    )
                }

                val failures = AtomicInteger(0)

                coroutineScope {
                    ids.map { id ->
                        async {
                            val success = deleteMediaInternal(id)
                            if (!success) failures.incrementAndGet()

                            _uiState.update { state ->
                                val progress = state.batchProgress
                                state.copy(
                                    batchProgress = progress?.copy(completed = progress.completed + 1)
                                )
                            }
                        }
                    }.awaitAll()
                }

                loadMediasInternal()

                val idsSet = ids.toSet()

                _uiState.update { state ->
                    state.copy(
                        batchProgress = null,
                        selectedIds = state.selectedIds - idsSet,
                        errorMessage = state.errorMessage ?: if (failures.get() > 0) {
                            if (ids.size == 1)
                                "Não foi possível excluir o arquivo"
                            else
                                "Alguns arquivos não puderam ser excluídos"
                        } else null
                    )
                }

            } finally {
                BackgroundTaskCoordinator.end(application)
                loadDiskUsage()
            }
        }
    }

    fun updateMedia(id: String, title: String) {
        viewModelScope.launch {
            try {
                val response = apiForMedia(id).updateMedia(
                    id = id,
                    request = dev.alexis.wirelessdrive.data.UpdateMediaRequest(
                        title = title
                    )
                )

                if (response.isSuccessful) {
                    _uiState.update { state ->

                        val index = state.medias.indexOfFirst { it.id == id }

                        if (index == -1) return@update state

                        val newList = state.medias.toMutableList()

                        newList[index] = newList[index].copy(
                            title = title
                        )

                        state.copy(medias = newList)
                    }
                } else {
                    if (handleMediaAuthFailure(id, response.code())) {
                        return@launch
                    }
                    _uiState.update {
                        it.copy(errorMessage = "Erro ao editar arquivo")
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(errorMessage = e.message)
                }
            }
        }
    }

    private suspend fun downloadMediaInternal(media: Media): Boolean {
        return try {

            _uiState.update {
                it.copy(
                    downloadingMedia = it.downloadingMedia + (media.id to 0f)
                )
            }

            withContext(Dispatchers.IO) {
                val mediaApi = clusterManager.apiFor(media.serverId, apiService)
                val streamUrlResponse = mediaApi.getMediaStreamUrl(media.id, type = "download")

                if (!streamUrlResponse.isSuccessful) {
                    if (handleMediaAuthFailure(media.id, streamUrlResponse.code())) {
                        throw CancellationException()
                    }
                    throw Exception("Erro HTTP ${streamUrlResponse.code()}")
                }

                val downloadUrl = streamUrlResponse.body()?.url
                    ?: throw Exception("URL de download inválida")

                val response = mediaApi.downloadFromUrl(downloadUrl)

                if (!response.isSuccessful) {
                    if (handleMediaAuthFailure(media.id, response.code())) {
                        throw CancellationException()
                    }
                    throw Exception("Erro HTTP ${response.code()}")
                }

                val body = response.body()
                    ?: throw Exception("Arquivo vazio")

                val extension = media.filename
                    ?.substringAfterLast('.', "")
                    ?.takeIf { it.isNotBlank() }

                val baseTitle = media.title
                    .replace(Regex("""\.[^.]+$"""), "")

                val fileName = buildString {
                    append(baseTitle)
                    extension?.let { append(".$it") }
                }

                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, media.mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }

                val resolver = application.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("Não foi possível criar o arquivo")

                resolver.openOutputStream(uri)?.use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(8192)

                        val total = body.contentLength()
                        var downloaded = 0L

                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break

                            output.write(buffer, 0, read)

                            downloaded += read

                            if (total > 0) {
                                _uiState.update {
                                    it.copy(
                                        downloadingMedia = it.downloadingMedia +
                                                (media.id to downloaded.toFloat() / total)
                                    )
                                }
                            }
                        }

                        output.flush()
                    }
                } ?: throw Exception("Não foi possível abrir o arquivo para escrita")
            }

            _uiState.update {
                it.copy(
                    downloadingMedia = it.downloadingMedia - media.id
                )
            }

            true

        } catch (e: Exception) {
            e.printStackTrace()
            _uiState.update {
                it.copy(
                    downloadingMedia = it.downloadingMedia - media.id
                )
            }
            false
        }
    }

    fun downloadMedias(medias: List<Media>) {
        if (medias.isEmpty()) return

        viewModelScope.launch {

            BackgroundTaskCoordinator.begin(application, "Baixando arquivos...")
            try {

                _uiState.update {
                    it.copy(
                        batchProgress = BatchProgress(
                            BatchOperationType.DOWNLOAD,
                            total = medias.size,
                            completed = 0
                        ),
                        errorMessage = null
                    )
                }

                var failures = 0

                for (media in medias) {

                    val success = downloadMediaInternal(media)

                    if (!success) failures++

                    _uiState.update { state ->
                        val progress = state.batchProgress
                        state.copy(
                            batchProgress = progress?.copy(completed = progress.completed + 1)
                        )
                    }
                }

                val idsSet = medias.map { it.id }.toSet()

                _uiState.update { state ->
                    state.copy(
                        batchProgress = null,
                        selectedIds = state.selectedIds - idsSet,
                        errorMessage = if (failures > 0) {
                            if (medias.size == 1)
                                "Não foi possível baixar o arquivo"
                            else
                                "Alguns arquivos não puderam ser baixados"
                        } else null
                    )
                }

            } finally {
                BackgroundTaskCoordinator.end(application)
            }
        }
    }

    fun loadMedias() {
        viewModelScope.launch {
            loadMediasInternal()
        }
    }

    fun loadDiskUsage() {
        viewModelScope.launch {
            try {
                val masterResponse = apiService.getDiskUsage()
                if (!masterResponse.isSuccessful) {
                    if (sessionManager.handleAuthFailure(masterResponse.code())) return@launch
                    throw IllegalStateException("Erro HTTP ${masterResponse.code()} ao consultar armazenamento")
                }
                val usages = mutableListOf(masterResponse.body() ?: return@launch)
                coroutineScope {
                    clusterManager.getEnabledServers().map { server ->
                        async {
                            try {
                                val response = clusterManager.apiFor(server.id, apiService).getDiskUsage()
                                if (response.isSuccessful) response.body() else null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }.awaitAll().filterNotNullTo(usages)
                }
                val totalBytes = usages.sumOf { it.sizeBytes }
                val usedBytes = usages.sumOf { it.usedBytes }
                val aggregate = DiskUsageResponse(
                    sizeBytes = totalBytes,
                    usedBytes = usedBytes,
                    availBytes = usages.sumOf { it.availBytes },
                    usePercent = if (totalBytes > 0) ((usedBytes * 100.0) / totalBytes).toInt() else 0
                )
                _uiState.update { it.copy(diskUsage = aggregate.toUiState()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(errorMessage = "Não foi possível atualizar o armazenamento: ${e.message}")
                }
            }
        }
    }

    private fun DiskUsageResponse.toUiState(): DiskUsageUi {
        val fraction = if (sizeBytes > 0) usedBytes.toFloat() / sizeBytes else 0f
        return DiskUsageUi(
            usedFormatted = formatBytes(usedBytes),
            totalFormatted = formatBytes(sizeBytes),
            percent = usePercent,
            fraction = fraction
        )
    }

    private fun formatBytes(bytes: Long): String {
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = 0

        while (value >= 1024 && unitIndex < units.lastIndex) {
            value /= 1024
            unitIndex++
        }

        val decimals = if (value < 10 && unitIndex > 0) 2 else 1
        return "%.${decimals}f %s".format(value, units[unitIndex])
    }

    private suspend fun loadMediasInternal() {
        val isFirstLoad = _uiState.value.medias.isEmpty()
        _uiState.update { it.copy(isLoading = isFirstLoad, isRefreshing = !isFirstLoad, errorMessage = null) }
        try {
            val masterResponse = apiService.getMedias()
            if (!masterResponse.isSuccessful) {
                if (sessionManager.handleAuthFailure(masterResponse.code())) {
                    _uiState.update { it.copy(isLoading = false, isRefreshing = false) }
                    return
                }
                throw IllegalStateException("Erro HTTP ${masterResponse.code()}")
            }
            val medias = masterResponse.body()?.medias.orEmpty()
                .map { it.copy(serverId = ClusterManager.MASTER_ID) }
                .toMutableList()
            coroutineScope {
                clusterManager.getEnabledServers().map { server ->
                    async {
                        try {
                            val response = clusterManager.apiFor(server.id, apiService).getMedias()
                            if (response.isSuccessful) {
                                response.body()?.medias.orEmpty().map {
                                    it.copy(serverId = server.id, serverUrl = server.address)
                                }
                            } else {
                                emptyList()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll().forEach(medias::addAll)
            }
            val sortedMedias = medias
                .distinctBy { it.id }
                .sortedByDescending { OffsetDateTime.parse(it.createdAt).toInstant() }
            _uiState.update {
                it.copy(medias = sortedMedias, isLoading = false, isRefreshing = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update {
                it.copy(isLoading = false, isRefreshing = false, errorMessage = "Erro ao conectar: ${e.message}")
            }
        }
    }

    private suspend fun apiForMedia(id: String): ApiService {
        val serverId = _uiState.value.medias.firstOrNull { it.id == id }?.serverId
        return clusterManager.apiFor(serverId, apiService)
    }

    private suspend fun handleMediaAuthFailure(id: String, code: Int): Boolean {
        if (code != 401 && code != 403) return false
        val serverId = _uiState.value.medias.firstOrNull { it.id == id }?.serverId
            ?: ClusterManager.MASTER_ID
        if (serverId == ClusterManager.MASTER_ID) {
            return sessionManager.handleAuthFailure(code)
        }
        clusterManager.setStatus(serverId, "unauthorized")
        _uiState.update {
            it.copy(errorMessage = "Autenticação necessária no servidor ${serverId}")
        }
        return true
    }
}