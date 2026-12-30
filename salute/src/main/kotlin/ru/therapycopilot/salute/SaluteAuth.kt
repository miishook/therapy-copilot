package ru.therapycopilot.salute

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SaluteToken(val accessToken: String, val expiresAtMillis: Long)

class SaluteException(val userMessage: String) : Exception(userMessage)

/** OAuth for SaluteSpeech. The GigaChat key is not used here. */
class SaluteAuth(
    private val http: OkHttpClient = defaultClient(),
    private val oauthUrl: String = OAUTH_URL,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var cached: SaluteToken? = null

    fun clear() {
        cached = null
    }

    fun token(authorizationKey: String, scope: String): SaluteToken {
        val current = cached
        if (current != null && current.expiresAtMillis - clock() >= 60_000) return current
        val fresh = request(authorizationKey, scope)
        cached = fresh
        return fresh
    }

    fun request(authorizationKey: String, scope: String): SaluteToken {
        val key = authorizationKey.trim()
        if (key.isEmpty()) throw SaluteException("Нет ключа SaluteSpeech.")
        if (scope !in SCOPES) throw SaluteException("Неизвестная область доступа SaluteSpeech.")
        val body = FormBody.Builder().add("scope", scope).build()
        val request = Request.Builder()
            .url(oauthUrl)
            .post(body)
            .header("Authorization", "Basic $key")
            .header("RqUID", UUID.randomUUID().toString())
            .header("Accept", "application/json")
            .build()
        val response = try {
            http.newCall(request).execute()
        } catch (_: Exception) {
            throw SaluteException("Нет защищённого соединения с сервером ключей SaluteSpeech.")
        }
        response.use {
            val text = it.body?.string().orEmpty()
            if (it.code == 401 || it.code == 403) {
                throw SaluteException("SaluteSpeech не принял ключ. Ключ GigaChat для этого не подходит.")
            }
            if (it.code !in 200..299) {
                throw SaluteException("Сервер ключей SaluteSpeech ответил кодом ${it.code}.")
            }
            val parsed = try {
                json.decodeFromString<TokenBody>(text)
            } catch (_: Exception) {
                throw SaluteException("Ответ сервера ключей SaluteSpeech не разобран.")
            }
            if (parsed.access_token.isBlank()) throw SaluteException("SaluteSpeech вернул пустой токен.")
            val expires = if (parsed.expires_at < 10_000_000_000L) parsed.expires_at * 1_000L else parsed.expires_at
            return SaluteToken(parsed.access_token, expires)
        }
    }

    @Serializable
    private data class TokenBody(val access_token: String = "", val expires_at: Long = 0)

    companion object {
        const val OAUTH_URL = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"
        val SCOPES = listOf("SALUTE_SPEECH_PERS", "SALUTE_SPEECH_CORP", "SALUTE_SPEECH_B2B")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

fun saluteStatusMessage(code: io.grpc.Status.Code, details: String?): String = when (code) {
    io.grpc.Status.Code.UNAUTHENTICATED -> "Токен SaluteSpeech не принят или истёк."
    io.grpc.Status.Code.PERMISSION_DENIED -> "Этому ключу недоступно распознавание SaluteSpeech."
    io.grpc.Status.Code.RESOURCE_EXHAUSTED ->
        if (details.orEmpty().contains("payment", ignoreCase = true)) {
            "Лимит SaluteSpeech закончился. Платный тариф сам не подключается."
        } else {
            "SaluteSpeech отклонил запрос: слишком много обращений."
        }
    io.grpc.Status.Code.INVALID_ARGUMENT -> "SaluteSpeech не принял параметры распознавания."
    io.grpc.Status.Code.UNAVAILABLE -> "Нет связи с SaluteSpeech."
    io.grpc.Status.Code.DEADLINE_EXCEEDED -> "SaluteSpeech не ответил вовремя."
    else -> "SaluteSpeech остановил распознавание."
}
