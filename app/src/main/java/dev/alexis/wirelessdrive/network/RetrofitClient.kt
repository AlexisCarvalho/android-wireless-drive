package dev.alexis.wirelessdrive.network

import dev.alexis.wirelessdrive.data.TokenManager
import okhttp3.OkHttpClient
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object RetrofitClient {

    @Volatile
    private var api: ApiService? = null

    fun getInstance(tokenManager: TokenManager): ApiService {
        return api ?: synchronized(this) {
            api ?: buildRetrofit(tokenManager).also { api = it }
        }
    }

    fun createForNode(baseUrl: String, token: String?): ApiService {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }
        val normalizedBaseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        val nodeBaseUrl = normalizedBaseUrl.toHttpUrl()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val original = chain.request()
                val request = original.newBuilder()
                if (!token.isNullOrBlank() &&
                    original.url.scheme == nodeBaseUrl.scheme &&
                    original.url.host == nodeBaseUrl.host &&
                    original.url.port == nodeBaseUrl.port
                ) {
                    request.header("Authorization", "Bearer $token")
                }
                chain.proceed(request.build())
            })
            .addInterceptor(logging)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
        return Retrofit.Builder()
            .baseUrl(normalizedBaseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }

    private fun buildRetrofit(tokenManager: TokenManager): ApiService {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor())
            .addInterceptor(AuthInterceptor(tokenManager))
            .addInterceptor(logging)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()

        val placeholderBaseUrl =
            if (ApiConfig.baseUrl.endsWith("/")) ApiConfig.baseUrl else "${ApiConfig.baseUrl}/"

        return Retrofit.Builder()
            .baseUrl(placeholderBaseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
}