package dev.alexis.wirelessdrive.network

import dev.alexis.wirelessdrive.data.AuthResponse
import dev.alexis.wirelessdrive.data.ClusterServerListResponse
import dev.alexis.wirelessdrive.data.ClusterServerRequest
import dev.alexis.wirelessdrive.data.DiskUsageResponse
import dev.alexis.wirelessdrive.data.GenerateThumbnailResponse
import dev.alexis.wirelessdrive.data.GenericResponse
import dev.alexis.wirelessdrive.data.LoginRequest
import dev.alexis.wirelessdrive.data.Media
import dev.alexis.wirelessdrive.data.MediaListResponse
import dev.alexis.wirelessdrive.data.MissingThumbnailsResponse
import dev.alexis.wirelessdrive.data.RegisterRequest
import dev.alexis.wirelessdrive.data.StreamUrlResponse
import dev.alexis.wirelessdrive.data.UpdateMediaRequest
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

interface ApiService {

    @POST("/api/users/login")
    suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

    @POST("/api/users/register")
    suspend fun register(@Body request: RegisterRequest): Response<AuthResponse>

    @GET("/api/servers")
    suspend fun getClusterServers(): Response<ClusterServerListResponse>

    @POST("/api/servers")
    suspend fun addClusterServer(@Body request: ClusterServerRequest): Response<GenericResponse>

    @PUT("/api/servers/{id}")
    suspend fun updateClusterServer(
        @Path("id") id: String,
        @Body request: ClusterServerRequest
    ): Response<GenericResponse>

    @DELETE("/api/servers/{id}")
    suspend fun deleteClusterServer(@Path("id") id: String): Response<GenericResponse>

    @GET("/api/media/owner")
    suspend fun getMedias(): Response<MediaListResponse>

    @GET("/api/media/{id}")
    suspend fun getMediaDetail(@Path("id") id: String): Response<Media>

    @GET("/api/media/{id}/stream-url")
    suspend fun getMediaStreamUrl(
        @Path("id") id: String,
        @Query("type") type: String? = null
    ): Response<StreamUrlResponse>

    // Used for both streaming (type omitted/"stream") and download
    // (type="download"): the URL is already ready (with a short-lived token)
    // from getMediaStreamUrl, so we just stream its bytes.
    @Streaming
    @GET
    suspend fun downloadFromUrl(@Url url: String): Response<ResponseBody>

    @Streaming
    @GET("/api/media/{id}/file")
    suspend fun getMediaFile(@Path("id") id: String): Response<ResponseBody>

    @PUT("/api/media/{id}")
    suspend fun updateMedia(
        @Path("id") id: String,
        @Body request: UpdateMediaRequest
    ): Response<GenericResponse>

    @DELETE("/api/media/{id}")
    suspend fun deleteMedia(@Path("id") id: String): Response<GenericResponse>

    @POST("/api/media/{id}/generate-thumbnail")
    suspend fun generateThumbnail(@Path("id") id: String): Response<GenerateThumbnailResponse>

    @DELETE("/api/media/{id}/delete-thumbnail")
    suspend fun deleteThumbnail(@Path("id") id: String): Response<GenericResponse>

    @GET("/api/media/owner/missing-thumbnails")
    suspend fun getMissingThumbnails(): Response<MissingThumbnailsResponse>

    @GET("/api/storage/disk-usage")
    suspend fun getDiskUsage(): Response<DiskUsageResponse>

    @Multipart
    @POST("/api/media/upload")
    suspend fun uploadMedia(
        @Part file: MultipartBody.Part,
        @Part("title") title: RequestBody
    ): Response<GenericResponse>
}