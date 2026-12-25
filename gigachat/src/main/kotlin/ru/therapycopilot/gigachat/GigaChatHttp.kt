package ru.therapycopilot.gigachat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

data class HttpTextResponse(
    val code: Int,
    val body: String,
    val retryAfterSeconds: Long?,
)

class GigaChatHttp(
    private val endpoints: GigaChatEndpoints,
    timeoutMillis: Long,
    client: OkHttpClient? = null,
) {
    private val http = client ?: OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    suspend fun oauth(authorizationKey: String): HttpTextResponse {
        requireAllowed(endpoints.oauthUrl)
        val request = Request.Builder()
            .url(endpoints.oauthUrl)
            .post("scope=GIGACHAT_API_PERS".toRequestBody(FORM))
            .header("Authorization", "Basic $authorizationKey")
            .header("RqUID", UUID.randomUUID().toString())
            .header("Accept", "application/json")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .build()
        return execute(request)
    }

    suspend fun models(accessToken: String): HttpTextResponse {
        requireAllowed(endpoints.modelsUrl())
        val request = Request.Builder()
            .url(endpoints.modelsUrl())
            .get()
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .build()
        return execute(request)
    }

    suspend fun chat(accessToken: String, jsonBody: String): HttpTextResponse {
        requireAllowed(endpoints.chatUrl())
        val request = Request.Builder()
            .url(endpoints.chatUrl())
            .post(jsonBody.toRequestBody(JSON))
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=utf-8")
            .build()
        return execute(request)
    }

    private suspend fun execute(request: Request): HttpTextResponse = withContext(Dispatchers.IO) {
        try {
            http.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    throw GigaChatException.Network("Перенаправление отклонено")
                }
                val retry = response.header("Retry-After")?.toLongOrNull()
                HttpTextResponse(response.code, response.body?.string().orEmpty(), retry)
            }
        } catch (error: SocketTimeoutException) {
            throw GigaChatException.Timeout("timeout")
        } catch (error: InterruptedIOException) {
            throw GigaChatException.Timeout("timeout")
        } catch (error: IOException) {
            if (error.message.orEmpty().contains("timeout", ignoreCase = true)) {
                throw GigaChatException.Timeout("timeout")
            }
            throw GigaChatException.Network("network")
        }
    }

    private fun requireAllowed(url: String) {
        val allowed = url.startsWith("https://ngw.devices.sberbank.ru:9443/") ||
            url.startsWith("https://api.giga.chat/") ||
            (endpoints.allowHttpForTests && (url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")))
        if (!allowed) {
            throw GigaChatException.Network("Адрес запроса не разрешён")
        }
    }

    companion object {
        private val FORM = "application/x-www-form-urlencoded".toMediaType()
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
