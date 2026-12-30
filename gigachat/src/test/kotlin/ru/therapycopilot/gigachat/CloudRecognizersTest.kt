package ru.therapycopilot.gigachat

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.therapycopilot.speech.CloudSpeechException
import ru.therapycopilot.speech.Wav
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class CloudRecognizersTest {
    private val calls = CopyOnWriteArrayList<String>()
    private val bodies = CopyOnWriteArrayList<String>()
    private val active = AtomicInteger()
    private val peak = AtomicInteger()
    @Volatile private var chatDelayMs = 0L
    @Volatile private var chatStatus = 200
    @Volatile private var deleteStatus = 200
    @Volatile private var hasKey = true
    private val wav = Wav.encode(FloatArray(32_000))

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { ex ->
            val path = ex.requestURI.path
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            calls += path
            bodies += ex.requestBody.readBytes().toString(Charsets.UTF_8)
            if (path == "/v1/chat/completions" && chatDelayMs > 0) Thread.sleep(chatDelayMs)
            val (code, body) = when (path) {
                "/oauth" -> 200 to """{"access_token":"t","expires_at":99999999}"""
                "/v1/files" -> 200 to """{"id":"abc-1","object":"file"}"""
                "/v1/chat/completions" -> chatStatus to
                    """{"choices":[{"finish_reason":"stop","message":{"content":"Привет, мир."}}],"usage":{"total_tokens":42}}"""
                else -> deleteStatus to """{"id":"abc-1"}"""
            }
            active.decrementAndGet()
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val lane = CloudLane()
    private val http = GigaChatHttp(GigaChatEndpoints("$base/oauth", base, true), 5_000, lane = lane)
    private val client = GigaChatClient(http, GigaChatTokenProvider(http, MutableClock(0)) { "test" })
    private val giga = GigaChatRecognizer(client, { "GigaChat-2-Pro" }, { hasKey }, { used += it })
    @Volatile private var used = 0
    private suspend fun settled() = lane.speech { }

    @After
    fun tearDown() = server.stop(0)

    @Test
    fun uploadsAsksDeletesAndCountsTokens() = runBlocking {
        val answer = giga.transcribe(wav)
        assertEquals("Привет, мир.", answer.text)
        assertEquals(42, answer.tokens)
        assertEquals(42, used)
        settled()
        assertEquals(listOf("/oauth", "/v1/files", "/v1/chat/completions", "/v1/files/abc-1/delete"), calls)
        assertTrue(bodies[1].contains("name=\"purpose\"") && bodies[1].contains("audio/wav"))
        assertTrue(bodies[2].contains("\"attachments\":[\"abc-1\"]") && bodies[2].contains("GigaChat-2-Pro"))
        assertTrue(bodies[2].contains(GigaChatRecognizer.INSTRUCTION))
    }

    @Test
    fun fileIsDeletedAfterChatErrorAndFailedDeleteIsRetried() = runBlocking {
        chatStatus = 500
        try {
            giga.transcribe(wav)
            fail()
        } catch (error: CloudSpeechException) {
            assertTrue(error.message!!.isNotEmpty())
        }
        settled()
        assertEquals("/v1/files/abc-1/delete", calls.last())
        chatStatus = 200
        deleteStatus = 500
        giga.transcribe(wav)
        settled()
        assertEquals(1, giga.undeletedFiles)
        deleteStatus = 200
        giga.transcribe(wav)
        settled()
        assertEquals(0, giga.undeletedFiles)
    }

    @Test
    fun missingKeyDoesNotCallNetwork() = runBlocking {
        hasKey = false
        try {
            giga.transcribe(wav)
            fail()
        } catch (_: CloudSpeechException) {
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun requestsNeverOverlapAndSpeechGoesBeforeWaitingHints() = runBlocking {
        chatDelayMs = 400
        val order = CopyOnWriteArrayList<String>()
        val hint = async(Dispatchers.Default) { client.complete("{}") { true }; order += "hint1" }
        while ("/v1/chat/completions" !in calls) Thread.sleep(10)
        val hint2 = async(Dispatchers.Default) { client.complete("{}") { true }; order += "hint2" }
        Thread.sleep(100)
        val speech = async(Dispatchers.Default) { giga.transcribe(wav); order += "speech" }
        awaitAll(hint, hint2, speech)
        assertEquals(1, peak.get())
        assertEquals(listOf("hint1", "speech", "hint2"), order)
    }

    @Test
    fun speechPreemptsBackgroundHint() = runBlocking {
        chatDelayMs = 3_000
        val started = System.currentTimeMillis()
        val background = async(Dispatchers.Default) {
            runCatching { CloudLane.background { client.complete("{}") { true } } }
        }
        while ("/v1/chat/completions" !in calls) Thread.sleep(10)
        chatDelayMs = 0
        giga.transcribe(wav)
        assertTrue(background.await().exceptionOrNull() is HintPreempted)
        assertTrue(System.currentTimeMillis() - started < 2_500)
    }
}
