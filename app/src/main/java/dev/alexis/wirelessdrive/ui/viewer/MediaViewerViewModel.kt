package dev.alexis.wirelessdrive.ui.viewer

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.alexis.wirelessdrive.data.ClusterManager
import dev.alexis.wirelessdrive.data.Media
import dev.alexis.wirelessdrive.data.SessionManager
import dev.alexis.wirelessdrive.data.TokenManager
import dev.alexis.wirelessdrive.data.UpdateMediaRequest
import dev.alexis.wirelessdrive.network.ApiConfig
import dev.alexis.wirelessdrive.network.ApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.File
import java.time.OffsetDateTime

// ByteArray in a data class causes the compiler to warn about the default
// equals()/hashCode() (which compare by reference, not by content) -- harmless
// here, since we don't compare UiState instances with each other.
data class MediaViewerUiState(
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val media: Media? = null,
    val localVideoUri: Uri? = null,
    val localAudioUri: Uri? = null,
    val imageBytes: ByteArray? = null,
    val authToken: String? = null,
    val canGoToPrevious: Boolean = false,
    val canGoToNext: Boolean = false,
    val canShuffle: Boolean = false,
    val playlist: List<Media> = emptyList(),
    // Needed because the resolved URI can
    // be textually identical to the previous one, so UI code that keys off the
    // URI alone wouldn't notice anything changed.
    val playbackRefreshVersion: Int = 0,
    val isPerformingMediaAction: Boolean = false,
    val actionMessage: String? = null
)

class MediaViewerViewModel(
    private val apiService: ApiService,
    private val tokenManager: TokenManager,
    private val sessionManager: SessionManager,
    private val clusterManager: ClusterManager,
    private val cacheDir: File,
    private val mediaId: String,
    private val initialServerId: String
) : ViewModel() {

    private val _uiState = MutableStateFlow(MediaViewerUiState())
    val uiState: StateFlow<MediaViewerUiState> = _uiState.asStateFlow()

    private var currentMediaId = mediaId
    private var availableMedias: List<Media> = emptyList()
    private var availableMediaIds: List<String> = emptyList()
    private var currentMediaIndex = -1
    private var currentMediaType = ""
    private var isRefreshingPlaybackAuth = false
    private var cachedMedias: List<Media>? = null

    init {
        loadMedia()
    }

    fun loadMedia(targetMediaId: String? = null) {
        viewModelScope.launch {
            val requestedMediaId = targetMediaId ?: currentMediaId
            currentMediaId = requestedMediaId

            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorMessage = null,
                    canGoToPrevious = false,
                    canGoToNext = false
                )
            }

            try {
                val detailResponse = apiForMedia(requestedMediaId).getMediaDetail(requestedMediaId)
                val media = detailResponse.body()?.copy(
                    serverId = serverIdFor(requestedMediaId)
                )

                if (!detailResponse.isSuccessful || media == null) {
                    if (handleMediaAuthFailure(requestedMediaId, detailResponse.code())) {
                        return@launch
                    }

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "Não foi possível carregar essa mídia"
                        )
                    }
                    return@launch
                }

                val medias = getMediaListCached() ?: return@launch

                currentMediaType = media.type

                availableMedias = medias.filter { it.type == currentMediaType }
                availableMediaIds = availableMedias.map { it.id }
                currentMediaIndex = availableMediaIds.indexOf(requestedMediaId)

                val canGoToPrevious = currentMediaIndex > 0
                val canGoToNext = currentMediaIndex >= 0 && currentMediaIndex < availableMediaIds.lastIndex
                val canShuffle = availableMediaIds.size > 1

                val token = clusterManager.tokenFor(media.serverId) ?: tokenManager.getTokenSync()

                when (media.type) {
                    "video" -> {
                        val streamUri = try {
                            resolvePlaybackUri(media.id)
                        } catch (e: HttpException) {
                            if (handleMediaAuthFailure(media.id, e.code())) {
                                return@launch
                            }
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Não foi possível carregar o vídeo"
                                )
                            }
                            return@launch
                        }

                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                media = media,
                                localVideoUri = streamUri,
                                localAudioUri = null,
                                imageBytes = null,
                                authToken = token,
                                canGoToPrevious = canGoToPrevious,
                                canGoToNext = canGoToNext,
                                canShuffle = canShuffle,
                                playlist = availableMedias
                            )
                        }
                    }

                    "audio" -> {
                        val streamUri = try {
                            resolvePlaybackUri(media.id)
                        } catch (e: HttpException) {
                            if (handleMediaAuthFailure(media.id, e.code())) {
                                return@launch
                            }
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Não foi possível carregar o áudio"
                                )
                            }
                            return@launch
                        }

                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                media = media,
                                localVideoUri = null,
                                localAudioUri = streamUri,
                                imageBytes = null,
                                authToken = token,
                                canGoToPrevious = canGoToPrevious,
                                canGoToNext = canGoToNext,
                                canShuffle = canShuffle,
                                playlist = availableMedias
                            )
                        }
                    }

                    else -> {
                        // The image is downloaded entirely into memory.
                        val fileResponse = apiForMedia(requestedMediaId).getMediaFile(requestedMediaId)
                        val body = fileResponse.body()

                        if (!fileResponse.isSuccessful || body == null) {
                            if (handleMediaAuthFailure(requestedMediaId, fileResponse.code())) {
                                return@launch
                            }

                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Não foi possível baixar o arquivo"
                                )
                            }
                            return@launch
                        }

                        val bytes = withContext(Dispatchers.IO) {
                            body.bytes()
                        }

                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                media = media,
                                localVideoUri = null,
                                localAudioUri = null,
                                imageBytes = bytes,
                                canGoToPrevious = canGoToPrevious,
                                canGoToNext = canGoToNext
                            )
                        }
                    }
                }

            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Erro ao carregar: ${e.message}"
                    )
                }
            }
        }
    }

    /**
     * Re-resolves the stream URL (and current auth token) for the media that's
     * currently playing, without touching `media`, the position in the
     * playlist, or the loading/error state.
     *
     * Call this when ExoPlayer fails to open a new HTTP connection with a
     * 401/403 -- which happens both when the access token has simply expired
     * mid-playback, and when the user seeks into a byte range that hasn't been
     * downloaded yet and the token expired in the meantime.
     */
    fun refreshPlaybackAuth() {
        if (isRefreshingPlaybackAuth) return
        val media = _uiState.value.media ?: return
        if (media.type != "video" && media.type != "audio") return

        isRefreshingPlaybackAuth = true
        viewModelScope.launch {
            try {
                if (!tokenManager.isLoggedIn()) {
                    return@launch
                }

                val streamUri = resolvePlaybackUri(media.id)
                val token = clusterManager.tokenFor(media.serverId) ?: tokenManager.getTokenSync()

                _uiState.update {
                    it.copy(
                        authToken = token,
                        localVideoUri = if (media.type == "video") streamUri else it.localVideoUri,
                        localAudioUri = if (media.type == "audio") streamUri else it.localAudioUri,
                        playbackRefreshVersion = it.playbackRefreshVersion + 1
                    )
                }
            } catch (e: HttpException) {
                handleMediaAuthFailure(media.id, e.code())
            } catch (_: Exception) {
                // Transient/network failure: best-effort, the next
                // 401/403 from ExoPlayer will trigger another attempt.
            } finally {
                isRefreshingPlaybackAuth = false
            }
        }
    }

    fun goToPreviousMedia() {
        if (currentMediaIndex < 0) return
        val previousMediaId = availableMediaIds.getOrNull(currentMediaIndex - 1)
        previousMediaId?.let { loadMedia(it) }
    }

    fun goToNextMedia() {
        if (currentMediaIndex < 0) return
        val nextMediaId = availableMediaIds.getOrNull(currentMediaIndex + 1)
        nextMediaId?.let { loadMedia(it) }
    }

    fun goToRandomMedia() {
        if (currentMediaIndex < 0 || availableMediaIds.size <= 1) return
        val candidateIds = availableMediaIds.filterIndexed { index, _ -> index != currentMediaIndex }
        val randomId = candidateIds.randomOrNull() ?: return
        loadMedia(randomId)
    }

    fun onExternalMediaChanged(mediaId: String) {
        if (mediaId == currentMediaId) return
        val media = availableMedias.firstOrNull { it.id == mediaId } ?: return

        currentMediaId = mediaId
        currentMediaIndex = availableMediaIds.indexOf(mediaId)

        _uiState.update {
            it.copy(
                media = media,
                canGoToPrevious = currentMediaIndex >= 0 && currentMediaIndex < availableMediaIds.lastIndex,
                canGoToNext = currentMediaIndex > 0,
                canShuffle = availableMediaIds.size > 1
            )
        }
    }

    /**
     * Returns the full media list, fetching it from the network only the
     * first time it's needed and reusing it afterwards. Returns null if the
     * request failed due to an expired session (already handled by
     * [SessionManager.handleAuthFailure] -- the caller should just
     * `return@launch`). Any other failure falls back to an empty list.
     */
    private suspend fun getMediaListCached(): List<Media>? {
        cachedMedias?.let { return it }

        val masterResponse = apiService.getMedias()
        if (!masterResponse.isSuccessful) {
            if (sessionManager.handleAuthFailure(masterResponse.code())) {
                return null
            }
            return emptyList()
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
                            response.body()?.medias.orEmpty().map { it.copy(serverId = server.id) }
                        } else emptyList()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().forEach(medias::addAll)
        }
        val sortedMedias = medias.distinctBy { it.id }
            .sortedByDescending { OffsetDateTime.parse(it.createdAt).toInstant() }
        cachedMedias = sortedMedias
        return sortedMedias
    }

    /**
     * Forces the next call to [loadMedia] to fetch a fresh media list instead
     * of reusing the cached one -- e.g. if the screen is ever kept alive
     * across an upload/delete happening elsewhere.
     */
    fun invalidateMediaList() {
        cachedMedias = null
    }

    fun generateThumbnail() {
        val media = _uiState.value.media ?: return
        if (_uiState.value.isPerformingMediaAction) return

        viewModelScope.launch {
            _uiState.update { it.copy(isPerformingMediaAction = true) }

            try {
                val response = apiForMedia(media.id).generateThumbnail(media.id)
                val body = response.body()

                if (!response.isSuccessful || body == null) {
                    if (handleMediaAuthFailure(media.id, response.code())) {
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            isPerformingMediaAction = false,
                            actionMessage = "Não foi possível gerar o thumbnail"
                        )
                    }
                    return@launch
                }

                updateCachedMedia(media.id) { it.copy(thumbnail = body.thumbnail) }

                _uiState.update {
                    it.copy(
                        isPerformingMediaAction = false,
                        actionMessage = "Thumbnail gerado"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isPerformingMediaAction = false,
                        actionMessage = "Erro ao gerar thumbnail: ${e.message}"
                    )
                }
            }
        }
    }

    fun deleteThumbnail() {
        val media = _uiState.value.media ?: return
        if (_uiState.value.isPerformingMediaAction) return

        viewModelScope.launch {
            _uiState.update { it.copy(isPerformingMediaAction = true) }

            try {
                val response = apiForMedia(media.id).deleteThumbnail(media.id)

                if (!response.isSuccessful) {
                    if (handleMediaAuthFailure(media.id, response.code())) {
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            isPerformingMediaAction = false,
                            actionMessage = "Não foi possível excluir o thumbnail"
                        )
                    }
                    return@launch
                }

                updateCachedMedia(media.id) { it.copy(thumbnail = null) }

                _uiState.update {
                    it.copy(
                        isPerformingMediaAction = false,
                        actionMessage = "Thumbnail excluído"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isPerformingMediaAction = false,
                        actionMessage = "Erro ao excluir thumbnail: ${e.message}"
                    )
                }
            }
        }
    }

    fun updateMediaTitle(title: String) {
        val media = _uiState.value.media ?: return
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty() || _uiState.value.isPerformingMediaAction) return

        viewModelScope.launch {
            _uiState.update { it.copy(isPerformingMediaAction = true) }

            try {
                val response = apiForMedia(media.id).updateMedia(
                    id = media.id,
                    request = UpdateMediaRequest(title = trimmedTitle)
                )

                if (!response.isSuccessful) {
                    if (handleMediaAuthFailure(media.id, response.code())) {
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            isPerformingMediaAction = false,
                            actionMessage = "Não foi possível editar o título"
                        )
                    }
                    return@launch
                }

                updateCachedMedia(media.id) { it.copy(title = trimmedTitle) }

                _uiState.update {
                    it.copy(
                        isPerformingMediaAction = false,
                        actionMessage = "Título atualizado"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isPerformingMediaAction = false,
                        actionMessage = "Erro ao editar título: ${e.message}"
                    )
                }
            }
        }
    }

    fun consumeActionMessage() {
        _uiState.update { it.copy(actionMessage = null) }
    }

    private fun updateCachedMedia(id: String, transform: (Media) -> Media) {
        cachedMedias = cachedMedias?.map { if (it.id == id) transform(it) else it }
        availableMedias = availableMedias.map { if (it.id == id) transform(it) else it }

        _uiState.update { state ->
            val currentMedia = state.media
            if (currentMedia?.id != id) return@update state
            state.copy(
                media = transform(currentMedia),
                playlist = state.playlist.map { if (it.id == id) transform(it) else it }
            )
        }
    }

    private suspend fun resolvePlaybackUri(mediaId: String): Uri {
        val mediaApi = apiForMedia(mediaId)
        val streamResponse = mediaApi.getMediaStreamUrl(mediaId)

        if (!streamResponse.isSuccessful) {
            throw HttpException(streamResponse)
        }

        val endpoint = streamResponse.body()?.url?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("URL de stream vazia")

        if (endpoint.startsWith("http://") || endpoint.startsWith("https://")) {
            return endpoint.toUri()
        }
        val baseUrl = clusterManager.addressFor(serverIdFor(mediaId)) ?: ApiConfig.baseUrl
        return "$baseUrl$endpoint".toUri()
    }

    private fun serverIdFor(id: String): String =
        (cachedMedias ?: availableMedias).firstOrNull { it.id == id }?.serverId
            ?: if (id == mediaId) initialServerId else ClusterManager.MASTER_ID

    private suspend fun apiForMedia(id: String): ApiService =
        clusterManager.apiFor(serverIdFor(id), apiService)

    private suspend fun handleMediaAuthFailure(id: String, code: Int): Boolean {
        if (code != 401 && code != 403) return false
        val serverId = serverIdFor(id)
        if (serverId == ClusterManager.MASTER_ID) {
            return sessionManager.handleAuthFailure(code)
        }
        clusterManager.setStatus(serverId, "unauthorized")
        _uiState.update {
            it.copy(
                errorMessage = "Autenticação necessária no servidor $serverId",
                isLoading = false,
                isPerformingMediaAction = false
            )
        }
        return true
    }
}