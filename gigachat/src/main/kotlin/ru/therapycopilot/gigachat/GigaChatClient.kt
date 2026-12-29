package ru.therapycopilot.gigachat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class ModelInfo(
    val id: String,
    val type: String?,
)

class GigaChatClient(
    private val http: GigaChatHttp,
    private val tokens: GigaChatTokenProvider,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun forget() {
        tokens.clear()
    }

    suspend fun listModels(): List<ModelInfo> {
        val response = authorized { token -> http.models(token) }
        if (response.code !in 200..299) {
            throw mapError(response)
        }
        val parsed = try {
            json.decodeFromString<ModelsDto>(response.body)
        } catch (_: Exception) {
            throw GigaChatException.Protocol("models json")
        }
        return parsed.data.map { ModelInfo(it.id, it.type) }
    }

    /** Speech uploads and deletions, ordered ahead of hints. */
    suspend fun <T> speech(call: suspend () -> T): T = http.speech(call)

    suspend fun complete(body: String, stillCurrent: () -> Boolean): HttpTextResponse {
        val response = authorized(stillCurrent) { token -> http.chat(token, body) }
        if (!stillCurrent()) {
            throw GigaChatException.Protocol("stale")
        }
        return response
    }

    suspend fun uploadWav(wav: ByteArray): HttpTextResponse = authorized { http.uploadWav(it, wav) }

    suspend fun deleteFile(id: String): HttpTextResponse = authorized { http.deleteFile(it, id) }

    private suspend fun authorized(
        stillCurrent: () -> Boolean = { true },
        call: suspend (String) -> HttpTextResponse,
    ): HttpTextResponse {
        val firstToken = tokens.accessToken()
        val first = call(firstToken)
        if (first.code != 401) {
            return first
        }
        if (!stillCurrent()) {
            return first
        }
        tokens.clear()
        val secondToken = tokens.refreshAfterUnauthorized(firstToken)
        return call(secondToken)
    }

    companion object {
        fun mapError(response: HttpTextResponse): GigaChatException = when (response.code) {
            401 -> GigaChatException.Auth("401")
            403 -> GigaChatException.Forbidden("403")
            404 -> GigaChatException.ModelMissing("404")
            429 -> GigaChatException.RateLimited("429", response.retryAfterSeconds)
            in 500..599 -> GigaChatException.Server("${response.code}")
            else -> GigaChatException.Protocol("http ${response.code}")
        }

        fun looksLikeSchemaError(response: HttpTextResponse): Boolean {
            if (response.code != 400 && response.code != 422) return false
            val text = response.body.lowercase()
            return text.contains("response_format") || text.contains("json_schema") || text.contains("schema")
        }
    }

    @Serializable
    private data class ModelsDto(
        val data: List<ModelDto> = emptyList(),
    )

    @Serializable
    private data class ModelDto(
        val id: String,
        val type: String? = null,
    )
}
