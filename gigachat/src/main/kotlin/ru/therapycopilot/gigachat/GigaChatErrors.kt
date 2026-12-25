package ru.therapycopilot.gigachat

sealed class GigaChatException(message: String) : Exception(message) {
    class Auth(message: String) : GigaChatException(message)
    class Forbidden(message: String) : GigaChatException(message)
    class RateLimited(message: String, val retryAfterSeconds: Long?) : GigaChatException(message)
    class Server(message: String) : GigaChatException(message)
    class Timeout(message: String) : GigaChatException(message)
    class Network(message: String) : GigaChatException(message)
    class ModelMissing(message: String) : GigaChatException(message)
    class SchemaUnsupported(message: String) : GigaChatException(message)
    class Protocol(message: String) : GigaChatException(message)
}

fun userMessage(error: Throwable): String = when (error) {
    is GigaChatException.Auth -> "Не удалось войти в GigaChat. Проверьте ключ на этом телефоне."
    is GigaChatException.Forbidden -> "GigaChat отказал в доступе. Платные услуги сами не включаются."
    is GigaChatException.RateLimited -> {
        val wait = error.retryAfterSeconds?.let { " Подождите $it с." } ?: ""
        "Слишком много запросов к GigaChat.$wait"
    }
    is GigaChatException.Server -> "GigaChat временно недоступен."
    is GigaChatException.Timeout -> "GigaChat не ответил за отведённое время."
    is GigaChatException.Network -> "Нет сети или защищённое соединение с GigaChat не установлено. Проверьте интернет на телефоне и повторите. HTTP не используется."
    is GigaChatException.ModelMissing -> "Выбранная модель недоступна. Выберите другую явно."
    is GigaChatException.SchemaUnsupported -> "Модель не приняла схему ответа. Можно явно переключить формат JSON."
    is GigaChatException.Protocol -> error.message ?: "Ответ GigaChat не разобран."
    else -> "Запрос к GigaChat не выполнен."
}
