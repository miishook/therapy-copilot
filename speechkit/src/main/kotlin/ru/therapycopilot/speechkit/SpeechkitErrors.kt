package ru.therapycopilot.speechkit

import io.grpc.Status

class SpeechkitException(val userMessage: String, val permanent: Boolean = false) : Exception(userMessage)

fun speechkitStatusMessage(code: Status.Code, details: String?): SpeechkitException {
    val text = details.orEmpty()
    return when (code) {
        Status.Code.UNAUTHENTICATED -> SpeechkitException("API-ключ Yandex SpeechKit не принят.", permanent = true)
        Status.Code.PERMISSION_DENIED -> SpeechkitException("У сервисного аккаунта нет роли ai.speechkit-stt.user.", permanent = true)
        Status.Code.RESOURCE_EXHAUSTED -> SpeechkitException(
            if (text.contains("quota", true) || text.contains("limit", true)) {
                "Квота Yandex SpeechKit исчерпана."
            } else {
                "Yandex SpeechKit временно ограничил запросы."
            },
            permanent = text.contains("quota", true),
        )
        Status.Code.INVALID_ARGUMENT -> SpeechkitException("Yandex SpeechKit не принял параметры распознавания.", permanent = true)
        Status.Code.UNAVAILABLE -> SpeechkitException("Нет связи с Yandex SpeechKit.")
        Status.Code.DEADLINE_EXCEEDED -> SpeechkitException("Yandex SpeechKit не ответил вовремя.")
        else -> SpeechkitException("Yandex SpeechKit остановил распознавание.")
    }
}
