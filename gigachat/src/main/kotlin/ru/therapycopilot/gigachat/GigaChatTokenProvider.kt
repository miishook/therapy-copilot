package ru.therapycopilot.gigachat

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class GigaChatTokenProvider(
    private val http: GigaChatHttp,
    private val clock: EpochClock,
    private val authorizationKey: () -> String?,
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var token: String? = null

    @Volatile
    private var expiresAtMillis: Long = 0

    fun peekToken(): String? = token

    fun clear() {
        token = null
        expiresAtMillis = 0
    }

    suspend fun accessToken(): String = mutex.withLock {
        val current = token
        if (current != null && expiresAtMillis - clock.nowMillis() >= 60_000) {
            return current
        }
        refreshLocked()
    }

    suspend fun refreshAfterUnauthorized(rejectedToken: String): String = mutex.withLock {
        val current = token
        if (current != null && current != rejectedToken && expiresAtMillis - clock.nowMillis() >= 60_000) {
            return current
        }
        refreshLocked()
    }

    private suspend fun refreshLocked(): String {
        val key = authorizationKey()?.trim().orEmpty()
        if (key.isEmpty()) {
            throw GigaChatException.Auth("missing key")
        }
        val response = http.oauth(key)
        if (response.code !in 200..299) {
            throw GigaChatException.Auth("oauth ${response.code}")
        }
        val parsed = try {
            json.decodeFromString<TokenResponse>(response.body)
        } catch (_: Exception) {
            throw GigaChatException.Protocol("oauth json")
        }
        if (parsed.access_token.isBlank()) {
            throw GigaChatException.Auth("empty token")
        }
        token = parsed.access_token
        expiresAtMillis = parsed.expires_at
        return parsed.access_token
    }

    @Serializable
    private data class TokenResponse(
        val access_token: String,
        val expires_at: Long,
    )
}
