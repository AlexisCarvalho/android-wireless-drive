package dev.alexis.wirelessdrive.data

import com.google.gson.annotations.SerializedName

/**
 * The backend (Go) returns fields with an initial uppercase letter
 * (ID, Title, Type...), @SerializedName maps these to Kotlin properties
 * using camelCase.
 */
data class Media(
    @SerializedName("ID") val id: String,
    @SerializedName("Title") val title: String,
    @SerializedName("Type") val type: String, // "image", "video", "audio", "others"
    @SerializedName("MimeType") val mimeType: String,
    @SerializedName("CreatedAt") val createdAt: String,
    @SerializedName("Thumbnail") val thumbnail: String?,
    @SerializedName("Filename") val filename: String?,
    @Transient val serverId: String? = null,
    @Transient val serverUrl: String? = null
)

data class MediaListResponse(
    val medias: List<Media>?
)

data class LoginRequest(
    val code: String,
    val password: String
)

data class RegisterRequest(
    val name: String,
    val code: String,
    val password: String
)

data class UpdateMediaRequest(
    val title: String
)

data class AuthResponse(
    val token: String?,
    val error: String?
)

data class GenericResponse(
    val message: String?,
    val error: String?
)

data class MissingThumbnailsResponse(
    val count: Int,
    val medias: List<Media>?
)

data class GenerateThumbnailResponse(
    val message: String,
    val thumbnail: String
)

data class StreamUrlResponse(
    @SerializedName("url") val url: String?
)

data class DiskUsageResponse(
    val sizeBytes: Long,
    val usedBytes: Long,
    val availBytes: Long,
    val usePercent: Int
)

data class ClusterServerListResponse(
    val servers: List<ClusterServerResponse>?
)

data class ClusterServerResponse(
    @SerializedName(value = "ID", alternate = ["id"]) val id: String,
    val name: String?,
    val address: String
)

data class ClusterServerRequest(
    val name: String,
    val address: String
)