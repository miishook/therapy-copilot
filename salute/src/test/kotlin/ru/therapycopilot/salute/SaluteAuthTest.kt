package ru.therapycopilot.salute

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class SaluteAuthTest {
    @Test
    fun oauthUsesSaluteScopeAndRejectsAMissingKey() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var seenScope = ""
        var seenAuth = ""
        server.createContext("/api/v2/oauth") { exchange ->
            seenAuth = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            seenScope = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val body = """{"access_token":"token-1","expires_at":${System.currentTimeMillis() + 1_800_000}}"""
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val auth = SaluteAuth(
                http = OkHttpClient(),
                oauthUrl = "http://127.0.0.1:${server.address.port}/api/v2/oauth",
            )
            val token = auth.token("c2FsdXRl", "SALUTE_SPEECH_PERS")
            assertEquals("token-1", token.accessToken)
            assertTrue(seenAuth.startsWith("Basic "))
            assertTrue(seenScope.contains("SALUTE_SPEECH_PERS"))
            assertTrue(seenScope.contains("GIGACHAT").not())
            val missing = runCatching { auth.request("", "SALUTE_SPEECH_PERS") }.exceptionOrNull()
            assertTrue(missing is SaluteException)
        } finally {
            server.stop(0)
        }
    }
}
