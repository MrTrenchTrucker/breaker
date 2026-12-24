package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

/* The ask for the server's version over a fake transport: an admin only, the request, and every other answer. */
class ServerVersionAskTest {

    private fun sessionOf(role: UserRole, base: String = "https://server.test/"): AddressedSession =
        AddressedSession(base, AuthSession("u1", "user", "token-a", role, setOf(TokenScope.TRANSCRIBE), 1L))

    private fun replying(status: Int, body: String): FakeStatusTransport =
        FakeStatusTransport().apply { reply = BytesReply(status, body.toByteArray(Charsets.UTF_8)) }

    private val good = """{"status":"ok","git_tag":"v1.2.3"}"""

    private fun ask(transport: FakeStatusTransport, session: AddressedSession? = sessionOf(UserRole.ADMIN)): String? =
        ServerVersionAsk(transport) { session }.ask()

    @Test
    fun `an admin gets the tag through one GET with the bearer and the small limits`() {
        val transport = replying(200, good)
        assertEquals("v1.2.3", ask(transport))
        val call = transport.requests.single()
        assertEquals(CallMethod.GET, call.method)
        assertEquals("https://server.test/v1/admin/health", call.url)
        assertEquals(listOf("Authorization" to "Bearer token-a"), call.headers)
        assertNull(call.body)
        assertEquals(1_500, call.limits.connectTimeoutMs)
        assertEquals(5_000, call.limits.readTimeoutMs)
        assertEquals(4_096L, call.limits.maxReplyBytes)
    }

    @Test
    fun `nothing is asked for a person who is not an admin or without a session`() {
        val transport = replying(200, good)
        assertNull(ask(transport, sessionOf(UserRole.USER)))
        assertNull(ask(transport, null))
        assertNull(ask(transport, sessionOf(UserRole.ADMIN, base = " ")))
        assertEquals(0, transport.requests.size)
    }

    @Test
    fun `any other answer is no version`() {
        assertNull(ask(replying(403, good)))
        assertNull(ask(replying(200, """{"status":"down","git_tag":"v1"}""")))
        assertNull(ask(replying(200, """{"status":"ok"}""")))
        assertNull(ask(replying(200, "$good trailing")))
        assertNull(ask(replying(200, "not a reply")))
        assertNull(ask(FakeStatusTransport().apply { failure = IOException("unreachable") }))
    }
}
