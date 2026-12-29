package ru.therapycopilot.gigachat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ru.therapycopilot.speech.CloudSpeechCancelled
import ru.therapycopilot.speech.CloudSpeechException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

class GigaChatRecognizer(
    private val client: GigaChatClient,
    private val model: () -> String,
) {
    private val sequence = Mutex()
    private val leftovers = ArrayList<String>()

    @Volatile
    var undeletedFiles: Int = 0
        private set

    suspend fun transcribe(wav: ByteArray, cancelled: () -> Boolean = { false }): String = sequence.withLock {
        // Not cancellable midway, so an uploaded file is always deleted.
        withContext(NonCancellable) {
            try {
                if (cancelled()) throw CloudSpeechCancelled()
                leftovers.toList().forEach { delete(it) }
                val upload = client.uploadWav(wav)
                if (upload.code !in 200..299) throw GigaChatClient.mapError(upload)
                val id = parse(upload.body) { it["id"]?.jsonPrimitive?.contentOrNull }
                if (id == null || !ID.matches(id)) throw GigaChatException.Protocol("file id")
                leftovers += id
                undeletedFiles = leftovers.size
                try {
                    if (cancelled()) throw CloudSpeechCancelled()
                    val response = client.complete(body(model(), id)) { true }
                    if (response.code !in 200..299) throw GigaChatClient.mapError(response)
                    transcript(response.body)
                } finally {
                    if (!delete(id)) delete(id)
                }
            } catch (error: GigaChatException) {
                throw when (error) {
                    is GigaChatException.Protocol -> CloudSpeechException("GigaChat отклонил запрос (${error.message}).")
                    is GigaChatException.Network -> CloudSpeechException("Нет связи с GigaChat.")
                    else -> CloudSpeechException(userMessage(error))
                }
            }
        }
    }

    private suspend fun delete(id: String): Boolean {
        val done = try {
            val code = client.deleteFile(id).code
            code in 200..299 || code == 404
        } catch (_: GigaChatException) {
            false
        }
        if (done) leftovers.remove(id)
        undeletedFiles = leftovers.size
        return done
    }

    private fun transcript(body: String): String {
        val (reason, content) = parse(body) { root ->
            val choice = root["choices"]!!.jsonArray[0].jsonObject
            val reason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
            val content = choice["message"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            reason to content
        } ?: throw GigaChatException.Protocol("chat json")
        if (reason == "blacklist") throw CloudSpeechException("Ответ GigaChat остановлен фильтром.", cooldown = false)
        if (reason != "stop" || content == null) throw CloudSpeechException("GigaChat вернул неполный ответ.", cooldown = false)
        return clean(content)
    }

    companion object {
        const val INSTRUCTION =
            "Запиши дословно, что сказано. Ничего не добавляй, не пересказывай, не отвечай. Если речи нет, верни пустую строку"
        val models = listOf(GigaChatModels.DEFAULT, GigaChatModels.ULTRA)
        private val ID = Regex("[A-Za-z0-9-]{1,64}")
        private val EMPTY = setOf("", "пустая строка", "речи нет", "в аудио нет речи", "в аудиозаписи нет речи")

        fun body(model: String, fileId: String): String = buildJsonObject {
            put("model", model)
            put("function_call", "auto")
            put("temperature", 0.1)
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

class DeepSeekRecognizer(
    private val key: () -> String?,
    private val url: String = URL,
    timeoutMillis: Long = 15_000,
    allowHttpForTests: Boolean = false,
) {
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    init {
        require(url == URL || (allowHttpForTests && url.startsWith("http://127.0.0.1:")))
    }

    suspend fun transcribe(wav: ByteArray): String = withContext(Dispatchers.IO) {
        val secret = key()?.trim().orEmpty()
        if (secret.isEmpty()) throw CloudSpeechException("Нет ключа DeepSeek.")
        if (wav.size > MAX_BYTES || (wav.size - 44) / 2 > MAX_SECONDS * 16_000) {
            throw CloudSpeechException("Кусок звука слишком большой для DeepSeek.", cooldown = false)
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val (code, text) = try {
            val request = Request.Builder().url(url).post(body).header("Authorization", "Bearer $secret").build()
            http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
        } catch (_: IllegalArgumentException) {
            throw CloudSpeechException("Ключ DeepSeek содержит недопустимые символы.")
        } catch (_: InterruptedIOException) {
            throw CloudSpeechException("DeepSeek не ответил за отведённое время.")
        } catch (_: IOException) {
            throw CloudSpeechException("Нет связи с DeepSeek.")
        }
        when (code) {
            in 200..299 -> Unit
            401, 403 -> throw CloudSpeechException("DeepSeek не принял ключ.")
            402 -> throw CloudSpeechException("На счёте DeepSeek недостаточно средств.")
            429 -> throw CloudSpeechException("Слишком много запросов к DeepSeek.")
            408, 504 -> throw CloudSpeechException("DeepSeek не ответил за отведённое время.")
            in 500..599 -> throw CloudSpeechException("DeepSeek временно недоступен.")
            else -> throw CloudSpeechException("DeepSeek отклонил запрос ($code).")
        }
        val result = parse(text) { root -> (root["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content }
        result?.trim() ?: throw CloudSpeechException("Ответ DeepSeek не разобран.")
    }

    companion object {
        const val URL = "https://api.deepseek.com/v1/tools/asr"
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_SECONDS = 120
    }
}

private fun <T> parse(body: String, read: (JsonObject) -> T?): T? = try {
    read(Json.parseToJsonElement(body).jsonObject)
} catch (_: Exception) {
    null
}
