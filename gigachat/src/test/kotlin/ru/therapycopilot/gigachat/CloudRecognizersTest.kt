package ru.therapycopilot.gigachat

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.therapycopilot.speech.CloudSpeechCancelled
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
    @Volatile private var chat = FakeGigaChatServer.validChat("stop", "Привет, мир.")
    @Volatile private var chatStatus = 200
    @Volatile private var deleteStatus = 200
    @Volatile private var asrStatus = 200
    @Volatile private var asr = """{"request_id":"r","text":"Добрый день","duration_ms":2000}"""
    @Volatile private var auth = ""
    private val wav = Wav.encode(FloatArray(32_000))

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { ex ->
            val path = ex.requestURI.path
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            calls += "${ex.requestMethod} $path"
            bodies += ex.requestBody.readBytes().toString(Charsets.UTF_8)
            auth = ex.requestHeaders.getFirst("Authorization")
            Thread.sleep(10)
            val (code, body) = when (path) {
                "/oauth" -> 200 to """{"access_token":"t","expires_at":99999999}"""
                "/v1/files" -> 200 to """{"id":"abc-1","object":"file"}"""
                "/v1/chat/completions" -> chatStatus to chat
                "/v1/files/abc-1/delete" -> deleteStatus to """{"id":"abc-1","deleted":true}"""
                else -> asrStatus to asr
            }
            active.decrementAndGet()
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val http = GigaChatHttp(GigaChatEndpoints("$base/oauth", base, true), 5_000, lane = Mutex())
    private val client = GigaChatClient(http, GigaChatTokenProvider(http, MutableClock(0)) { "test" })
    private val giga = GigaChatRecognizer(client) { "GigaChat-3-Ultra" }
    private val deepSeek = DeepSeekRecognizer({ "test-key" }, "$base/v1/tools/asr", 5_000, true)

    @After
    fun tearDown() = server.stop(0)

    private suspend fun failure(block: suspend () -> Unit): CloudSpeechException {
        try {
            block()
        } catch (error: CloudSpeechException) {
            return error
        }
        fail("expected failure")
        throw AssertionError()
    }

    @Test
    fun gigaUploadsAsksAndDeletes() = runBlocking {
        assertEquals("Привет, мир.", giga.transcribe(wav))
        assertEquals(listOf("POST /oauth", "POST /v1/files", "POST /v1/chat/completions", "POST /v1/files/abc-1/delete"), calls)
        assertTrue(bodies[1].contains("name=\"purpose\"") && bodies[1].contains("general") && bodies[1].contains("audio/wav"))
        assertTrue(bodies[2].contains("\"attachments\":[\"abc-1\"]"))
        assertTrue(bodies[2].contains("GigaChat-3-Ultra") && bodies[2].contains(GigaChatRecognizer.INSTRUCTION))
    }

    @Test
    fun gigaDeletesAfterErrorsAndCancel() = runBlocking {
        chatStatus = 500
        failure { giga.transcribe(wav) }
        assertEquals("POST /v1/files/abc-1/delete", calls.last())
        chatStatus = 200
        chat = FakeGigaChatServer.validChat("blacklist", "x")
        failure { giga.transcribe(wav) }
        assertEquals("POST /v1/files/abc-1/delete", calls.last())
        calls.clear()
        try {
            giga.transcribe(wav) { calls.isNotEmpty() }
            fail()
        } catch (_: CloudSpeechCancelled) {
        }
        assertEquals(listOf("POST /v1/files", "POST /v1/files/abc-1/delete"), calls)
    }

    @Test
    fun failedDeleteIsRetriedLater() = runBlocking {
        deleteStatus = 500
        giga.transcribe(wav)
        assertEquals(1, giga.undeletedFiles)
        deleteStatus = 200
        giga.transcribe(wav)
        assertEquals(0, giga.undeletedFiles)
    }

    @Test
    fun gigaRequestsNeverOverlap() = runBlocking {
        (1..4).map { i ->
            async(Dispatchers.Default) { if (i % 2 == 0) giga.transcribe(wav) else client.complete("{}") { true }.body }
        }.awaitAll()
        assertEquals(1, peak.get())
    }

    @Test
    fun emptyAnswers() {
        assertEquals("", GigaChatRecognizer.clean("\"\""))
        assertEquals("", GigaChatRecognizer.clean("Пустая строка."))
        assertEquals("Да.", GigaChatRecognizer.clean(" Да. "))
    }

    @Test
    fun deepSeekSendsFile() = runBlocking {
        assertEquals("Добрый день", deepSeek.transcribe(wav))
        assertEquals("POST /v1/tools/asr", calls.single())
        assertEquals("Bearer test-key", auth)
        assertTrue(bodies.single().contains("name=\"file\""))
    }

    @Test
    fun deepSeekErrors() = runBlocking {
        for (code in listOf(400, 401, 402, 413, 429, 503)) {
            asrStatus = code
            failure { deepSeek.transcribe(wav) }
        }
        asrStatus = 200
        asr = "{}"
        failure { deepSeek.transcribe(wav) }
        calls.clear()
        failure { deepSeek.transcribe(ByteArray(44 + 121 * 32_000)) }
        assertTrue(calls.isEmpty())
    }
}
