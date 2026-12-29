package ru.therapycopilot.gigachat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ru.therapycopilot.hint.engine.EngineOutcome
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.SpeakerRole
import ru.therapycopilot.hint.model.Utterance
import ru.therapycopilot.hint.pipeline.HintPipeline
import ru.therapycopilot.hint.pipeline.PipelineResult

class GigaChatClientTest {
    private lateinit var server: FakeGigaChatServer
    private lateinit var clock: MutableClock
    private val start = 1_700_000_000_000L

    @Before
    fun setUp() {
        server = FakeGigaChatServer()
        clock = MutableClock(start)
        server.expiresAt = start + 30 * 60_000
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun correctionParserReadsTextAndRole() {
        val body = FakeGigaChatServer.validChat("stop", """{"text":"Мне тревожно.","role":"interlocutor"}""")
        val parsed = CorrectionRequestFactory.parse(body)
        assertEquals("Мне тревожно.", parsed?.text)
        assertEquals("interlocutor", parsed?.role)
        val request = CorrectionRequestFactory.chatBody("GigaChat-2-Pro", "мне тревожно", "unclear", emptyList())
        assertTrue(request.contains("мне тревожно"))
        assertFalse(request.contains("audio"))
    }

    @Test
    fun defaultModelStaysProAndUltraIsSelectable() {
        assertEquals("GigaChat-2-Pro", GigaChatModels.DEFAULT)
        assertTrue(GigaChatModels.selectable.contains(GigaChatModels.ULTRA))
        assertEquals("GigaChat-2-Pro", CloudSession().selectedModel)
    }

    @Test
    fun oauthSendsExpectedHeadersAndDoesNotReencodeKey() = runBlocking {
        val key = "already-basic-key"
        val tokens = provider(key)
        tokens.accessToken()
        assertEquals(1, server.oauthCalls.get())
        val headers = server.oauthHeaders.single()
        assertEquals("Basic $key", headers["authorization"])
        assertTrue(headers["rquid"].orEmpty().length >= 32)
        assertEquals("application/json", headers["accept"])
        assertTrue(headers["content-type"].orEmpty().startsWith("application/x-www-form-urlencoded"))
    }

    @Test
    fun tokenReusedAtMinuteZeroAndTwentyNineThenRefreshedAtFortyFive() = runBlocking {
        val tokens = provider("test-key")
        tokens.accessToken()
        assertEquals(1, server.oauthCalls.get())
        clock.advanceMinutes(29)
        tokens.accessToken()
        assertEquals(1, server.oauthCalls.get())
        clock.set(start + 45 * 60_000)
        server.expiresAt = clock.nowMillis() + 30 * 60_000
        tokens.accessToken()
        assertEquals(2, server.oauthCalls.get())
    }

    @Test
    fun concurrentTokenRequestsShareOneOauthExchange() = runBlocking {
        val tokens = provider("test-key")
        val results = (1..8).map { async { tokens.accessToken() } }.awaitAll()
        assertTrue(results.all { it == "test-access-token" })
        assertEquals(1, server.oauthCalls.get())
    }

    @Test
    fun unauthorizedChatRefreshesTokenOnce() = runBlocking {
        server.chatStatusOnce = 401
        val engine = engine()
        val outcome = engine.suggest(sampleContext())
        assertTrue(outcome is EngineOutcome.HintReady)
        assertEquals(2, server.oauthCalls.get())
        assertEquals(2, server.chatCalls.get())
        assertTrue(server.chatAuth.all { it == "Bearer test-access-token" })
    }

    @Test
    fun forbiddenRateLimitAndServerErrorsDoNotExposeBody() = runBlocking {
        val engine = engine()
        server.chatStatus = 403
        val forbidden = engine.suggest(sampleContext()) as EngineOutcome.Failed
        assertFalse(forbidden.reason.contains("hidden"))

        server.chatStatus = 429
        server.retryAfter = "7"
        val limited = engine.suggest(sampleContext(version = 2)) as EngineOutcome.Failed
        assertTrue(limited.reason.contains("7"))
        assertFalse(limited.reason.contains("hidden"))

        server.chatStatus = 503
        val serverError = engine.suggest(sampleContext(version = 3)) as EngineOutcome.Failed
        assertFalse(serverError.reason.contains("hidden"))
    }

    @Test
    fun timeoutIsReported() = runBlocking {
        server.chatDelayMs = 1_500
        val engine = engine(timeoutMs = 300)
        val outcome = engine.suggest(sampleContext())
        assertTrue("expected timeout failure, got $outcome", outcome is EngineOutcome.Failed)
        assertTrue((outcome as EngineOutcome.Failed).reason.contains("время"))
    }

    @Test
    fun filteredAndInvalidJsonAreNotShown() = runBlocking {
        val pipeline = HintPipeline()
        server.chatBody = FakeGigaChatServer.validChat("blacklist")
        val filtered = pipeline.run(engine(), sampleContext())
        assertTrue(filtered is PipelineResult.Hidden)

        server.chatBody = FakeGigaChatServer.validChat("stop", "это не json")
        val invalid = pipeline.run(engine(), sampleContext(version = 2))
        assertTrue(invalid is PipelineResult.Hidden)
    }

    @Test
    fun contextChangeDropsLateResult() = runBlocking {
        server.chatDelayMs = 400
        val session = CloudSession().also { it.grantConsent() }
        val gate = RequestGate()
        val engine = engine(session = session, gate = gate)
        val pending = async(Dispatchers.Default) { engine.suggest(sampleContext()) }
        val started = withContext(Dispatchers.IO) {
            server.chatStarted.await(2, java.util.concurrent.TimeUnit.SECONDS)
        }
        assertTrue(started)
        gate.invalidate()
        val outcome = pending.await()
        assertTrue("late result must be dropped, got $outcome", outcome is EngineOutcome.Cancelled)
    }

    @Test
    fun revokedConsentStopsFurtherSends() = runBlocking {
        val session = CloudSession().also { it.grantConsent() }
        val engine = engine(session = session)
        session.revokeConsent()
        val outcome = engine.suggest(sampleContext())
        assertTrue(outcome is EngineOutcome.Failed)
        assertEquals(0, server.chatCalls.get())
        assertEquals(0, server.oauthCalls.get())
    }

    @Test
    fun localSafetyDoesNotSendDialog() = runBlocking {
        val engine = engine()
        val context = sampleContext(text = "Я собираюсь покончить с собой сегодня.")
        val outcome = engine.suggest(context)
        assertTrue(outcome is EngineOutcome.HintReady)
        assertEquals(0, server.chatCalls.get())
        assertEquals(0, server.oauthCalls.get())
    }

    @Test
    fun requestBodyOmitsFreeNoteAndUsesBearer() = runBlocking {
        engine().suggest(sampleContext())
        val body = server.chatBodies.single()
        assertTrue(body.contains("\"stream\":false"))
        assertTrue(body.contains("\"max_tokens\":256"))
        assertTrue(body.contains("GigaChat-2-Pro"))
        assertFalse(body.contains("свободная заметка"))
        assertEquals("Bearer test-access-token", server.chatAuth.single())
    }

    private fun provider(key: String): GigaChatTokenProvider {
        val http = http(20_000)
        return GigaChatTokenProvider(http, clock) { key }
    }

    private fun engine(
        timeoutMs: Long = 20_000,
        session: CloudSession = CloudSession().also { it.grantConsent() },
        gate: RequestGate = RequestGate(),
    ): GigaChatHintEngine {
        val http = http(timeoutMs)
        val tokens = GigaChatTokenProvider(http, clock) { "test-key" }
        val client = GigaChatClient(http, tokens)
        return GigaChatHintEngine(client, session, gate)
    }

    private fun http(timeoutMs: Long) = GigaChatHttp(
        GigaChatEndpoints(
            oauthUrl = server.baseUrl + "/api/v2/oauth",
            apiBaseUrl = server.baseUrl,
            allowHttpForTests = true,
        ),
        timeoutMs,
    )

    private fun sampleContext(version: Int = 1, text: String = "Я отменяю встречи, и на час становится легче.") =
        DialogueContext(
            meetingId = "meet",
            contextVersion = version,
            approach = Approach.ACT,
            goalId = "act-avoidance",
            utterances = listOf(Utterance(SpeakerRole.INTERLOCUTOR, text)),
        )
}
