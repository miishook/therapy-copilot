package ru.therapycopilot.gigachat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import ru.therapycopilot.speech.CloudText
import ru.therapycopilot.speech.CloudSpeechException

class GigaChatRecognizer(
    private val client: GigaChatClient,
    private val model: () -> String,
    private val hasKey: () -> Boolean = { true },
    private val onTokens: (Int) -> Unit = {},
) {
    private val leftovers = ArrayList<String>()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    @Volatile
    var undeletedFiles: Int = 0
        private set

    /**
     * Upload, recognize, delete in one turn of the lane. The caller gets the text before
     * deletion finishes; the next request still waits for it.
     */
    suspend fun transcribe(wav: ByteArray, abandoned: () -> Boolean = { false }): CloudText {
        if (!hasKey()) throw CloudSpeechException("Нет ключа GigaChat.")
        val result = CompletableDeferred<CloudText>()
        val copy = wav.copyOf()
        cleanup.launch {
            try {
                client.speech {
                    try {
                        if (abandoned()) throw CloudSpeechException("Запрос отменён.")
                        synchronized(lock) { leftovers.toList() }.forEach { delete(it) }
                        val upload = client.uploadWav(copy)
                        if (upload.code !in 200..299) throw GigaChatClient.mapError(upload)
                        val id = parse(upload.body) { it["id"]?.jsonPrimitive?.contentOrNull }
                        if (id == null || !ID.matches(id)) throw GigaChatException.Protocol("file id")
                        try {
                            if (abandoned()) throw CloudSpeechException("Запрос отменён.")
                            val response = client.complete(body(model(), id)) { true }
                            if (response.code !in 200..299) throw GigaChatClient.mapError(response)
                            result.complete(transcript(response.body))
                        } catch (error: Exception) {
                            result.completeExceptionally(readable(error))
                        } finally {
                            if (!delete(id) && !delete(id)) synchronized(lock) {
                                leftovers += id
                                undeletedFiles = leftovers.size
                            }
                        }
                    } catch (error: Exception) {
                        result.completeExceptionally(readable(error))
                    }
                }
            } finally {
                copy.fill(0)
            }
        }
        return result.await()
    }

    private fun readable(error: Exception): CloudSpeechException = when (error) {
        is CloudSpeechException -> error
        is GigaChatException.Protocol -> CloudSpeechException("GigaChat отклонил запрос (${error.message}).")
        is GigaChatException.Network -> CloudSpeechException("Нет связи с GigaChat.")
        else -> CloudSpeechException(userMessage(error))
    }

    private suspend fun delete(id: String): Boolean {
        val done = try {
            val code = client.deleteFile(id).code
            code in 200..299 || code == 404
        } catch (_: GigaChatException) {
            false
        }
        if (done) synchronized(lock) {
            leftovers.remove(id)
            undeletedFiles = leftovers.size
        }
        return done
    }

    private fun transcript(body: String): CloudText {
        val tokens = usageTokens(body)
        if (tokens != null) onTokens(tokens)
        val (reason, content) = parse(body) { root ->
            val choice = root["choices"]!!.jsonArray[0].jsonObject
            choice["finish_reason"]?.jsonPrimitive?.contentOrNull to
                choice["message"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
        } ?: throw GigaChatException.Protocol("chat json")
        if (reason == "blacklist") throw CloudSpeechException("Ответ GigaChat остановлен фильтром.")
        if (reason != "stop" || content == null) throw CloudSpeechException("GigaChat вернул неполный ответ.")
        return CloudText(clean(content), tokens)
    }

    companion object {
        const val INSTRUCTION =
            "Дословно запиши речь на русском языке из этой аудиозаписи. Ничего не добавляй, не исправляй, не пересказывай и не отвечай на содержание. " +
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
