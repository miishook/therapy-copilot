package ru.therapycopilot.gigachat

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FakeGigaChatServer {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val oauthCalls = AtomicInteger()
    val modelCalls = AtomicInteger()
    val chatCalls = AtomicInteger()
    val oauthHeaders = CopyOnWriteArrayList<Map<String, String>>()
    val chatBodies = CopyOnWriteArrayList<String>()
    val chatAuth = CopyOnWriteArrayList<String>()

    @Volatile var oauthStatus = 200
    @Volatile var chatStatus = 200
    @Volatile var chatStatusOnce: Int? = null
    @Volatile var modelsStatus = 200
    @Volatile var chatDelayMs = 0L
    @Volatile var expiresAt: Long = 0
    @Volatile var chatBody: String = validChat("stop")
    @Volatile var retryAfter: String? = null
    val chatStarted = CountDownLatch(1)

    val baseUrl: String
        get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/api/v2/oauth") { exchange -> handleOauth(exchange) }
        server.createContext("/v1/models") { exchange -> handleModels(exchange) }
        server.createContext("/v1/chat/completions") { exchange -> handleChat(exchange) }
        server.start()
    }

    fun stop() {
        server.stop(0)
    }

    private fun handleOauth(exchange: HttpExchange) {
        oauthCalls.incrementAndGet()
        oauthHeaders += exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString() }
        val body = if (oauthStatus in 200..299) {
            """{"access_token":"test-access-token","expires_at":$expiresAt}"""
        } else {
            """{"message":"no"}"""
        }
        respond(exchange, oauthStatus, body)
    }

    private fun handleModels(exchange: HttpExchange) {
        modelCalls.incrementAndGet()
        respond(exchange, modelsStatus, """{"object":"list","data":[{"id":"GigaChat-2-Pro","object":"model","type":"chat"}]}""")
    }

    private fun handleChat(exchange: HttpExchange) {
        chatCalls.incrementAndGet()
        chatStarted.countDown()
        chatAuth += exchange.requestHeaders.getFirst("Authorization").orEmpty()
        chatBodies += exchange.requestBody.bufferedReader().readText()
        if (chatDelayMs > 0) Thread.sleep(chatDelayMs)
        val once = chatStatusOnce
        val status = if (once != null) {
            chatStatusOnce = null
            once
        } else {
            chatStatus
        }
        if (retryAfter != null) {
            exchange.responseHeaders.add("Retry-After", retryAfter)
        }
        val body = if (status in 200..299) chatBody else """{"message":"hidden"}"""
        respond(exchange, status, body)
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    companion object {
        fun validChat(reason: String, content: String = validHintJson()): String {
            val escaped = content.replace("\\", "\\\\").replace("\"", "\\\"")
            return """{"choices":[{"finish_reason":"$reason","index":0,"message":{"role":"assistant","content":"$escaped"}}],"model":"GigaChat-2-Pro:test"}"""
        }

        fun validHintJson(): String =
            """{"type":"question","approach":"ACT","cue":"Цена избегания?","phrase":"А как отмена встреч влияет на вашу жизнь?","basis":"Я отменяю встречи","confidence":"medium"}"""
    }
}
