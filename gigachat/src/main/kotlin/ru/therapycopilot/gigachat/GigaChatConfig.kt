package ru.therapycopilot.gigachat

data class GigaChatEndpoints(
    val oauthUrl: String = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth",
    val apiBaseUrl: String = "https://api.giga.chat",
    val allowHttpForTests: Boolean = false,
) {
    fun modelsUrl(): String = apiBaseUrl.trimEnd('/') + "/v1/models"
    fun filesUrl(): String = apiBaseUrl.trimEnd('/') + "/v1/files"
    fun chatUrl(): String = apiBaseUrl.trimEnd('/') + "/v1/chat/completions"
}

object GigaChatModels {
    const val DEFAULT = "GigaChat-2-Pro"
    const val COMPARE = "GigaChat-2"
    const val MAX = "GigaChat-2-Max"
    const val ULTRA = "GigaChat-3-Ultra"
    val selectable = listOf(DEFAULT, COMPARE, "GigaChat-2-Max", ULTRA)
}

data class GigaChatTimeouts(
    val standMillis: Long = 20_000,
)
