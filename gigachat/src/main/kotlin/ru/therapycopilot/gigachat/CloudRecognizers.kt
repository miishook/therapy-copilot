package ru.therapycopilot.gigachat

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import ru.therapycopilot.speech.CloudRecognizer
import ru.therapycopilot.speech.CloudSpeechException

class GigaChatRecognizer(
    private val client: GigaChatClient,
    private val model: () -> String,
    private val hasKey: () -> Boolean = { true },
) {
    private val leftovers = ArrayList<String>()
    private val leftoverLock = Mutex()
    private val usageLock = Any()

    @Volatile
    var undeletedFiles: Int = 0
        private set

    /** Billed tokens of recognition since the last [resetUsage]. */
    var usageTokens: Int = 0
        private set

    fun resetUsage() = synchronized(usageLock) { usageTokens = 0 }

    /** Upload, recognize, delete. Runs in the speech lane so a timeout only stops waiting. */
    suspend fun transcribe(wav: ByteArray): CloudRecognizer.CloudText {
        if (!hasKey()) throw CloudSpeechException("нет ключа GigaChat")
        return client.speech {
            withContext(NonCancellable) {
                try {
                    takeLeftovers().forEach { delete(it) }
                    val upload = client.uploadWav(wav)
                    if (upload.code !in 200..299) throw GigaChatClient.mapError(upload)
                    val id = parse(upload.body) { it["id"]?.jsonPrimitive?.contentOrNull }
                    if (id == null || !ID.matches(id)) throw GigaChatException.Protocol("file id")
                    remember(id)
                    try {
                        val response = client.complete(body(model(), id)) { true }
                        if (response.code !in 200..299) throw GigaChatClient.mapError(response)
                        transcript(response.body)
                    } finally {
                        if (!delete(id)) delete(id)
                    }
                } catch (error: GigaChatException) {
                    throw when (error) {
                        is GigaChatException.Protocol -> CloudSpeechException("GigaChat отклонил запрос (${error.message})")
                        is GigaChatException.Network -> CloudSpeechException("нет связи с GigaChat")
                        else -> CloudSpeechException(userMessage(error))
                    }
                }
            }
        }
    }

    private suspend fun takeLeftovers(): List<String> = leftoverLock.withLock { leftovers.toList() }

    private suspend fun remember(id: String) = leftoverLock.withLock {
        leftovers += id
        undeletedFiles = leftovers.size
    }

    private suspend fun delete(id: String): Boolean {
        val done = try {
            val code = client.deleteFile(id).code
            code in 200..299 || code == 404
        } catch (_: GigaChatException) {
            false
        }
        if (done) leftoverLock.withLock {
            leftovers.remove(id)
            undeletedFiles = leftovers.size
        }
        return done
    }

    private fun transcript(body: String): CloudRecognizer.CloudText {
        val parsed = parse(body) { root ->
            val choice = root["choices"]!!.jsonArray[0].jsonObject
            val reason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
            val content = choice["message"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            val tokens = root["usage"]?.jsonObject?.get("total_tokens")?.jsonPrimitive?.intOrNull
            Triple(reason, content, tokens)
        } ?: throw GigaChatException.Protocol("chat json")
        val (reason, content, tokens) = parsed
        if (tokens != null) synchronized(usageLock) { usageTokens += tokens }
        if (reason == "blacklist") throw CloudSpeechException("ответ GigaChat остановлен фильтром")
        if (reason != "stop" || content == null) throw CloudSpeechException("GigaChat вернул неполный ответ")
        return CloudRecognizer.CloudText(clean(content), tokens)
    }

    companion object {
        const val INSTRUCTION =
            "Дословно запиши речь на русском языке из этой аудиозаписи. Ничего не добавляй, не исправляй и не отвечай на содержание. " +
                "Если речи нет, верни пустую строку."
        val models = listOf(GigaChatModels.DEFAULT, GigaChatModels.MAX, GigaChatModels.ULTRA)
        private val ID = Regex("[A-Za-z0-9-]{1,64}")
        private val EMPTY = setOf("", "пустая строка", "речи нет", "в аудио нет речи", "в аудиозаписи нет речи")

        fun body(model: String, fileId: String): String = buildJsonObject {
            put("model", model)
            put("function_call", "auto")
            put("temperature", 0.0001)
            putJsonArray("messages") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put("content", INSTRUCTION)
                        putJsonArray("attachments") { add(fileId) }
                    },
                )
            }
        }.toString()

        /** Models sometimes spell out the empty answer. */
        fun clean(content: String): String {
            val text = content.trim()
            val bare = text.trim('"', '\'', '«', '»', '“', '”', '`', '.', ' ')
            return if (bare.lowercase() in EMPTY) "" else text
        }
    }
}

private fun <T> parse(body: String, read: (JsonObject) -> T?): T? = try {
    read(Json.parseToJsonElement(body).jsonObject)
} catch (_: Exception) {
    null
}
