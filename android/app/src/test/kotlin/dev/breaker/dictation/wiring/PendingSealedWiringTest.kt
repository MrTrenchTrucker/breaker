package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.sync.PullTransportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The pending-sealed wiring (ADR-018, issue #19): pendingSealedTransport builds the app's
 * PendingSealedTransport, one `GET /v1/sync/pending-sealed` over the addressed session, and only when
 * sync is on. The HTTP transport is a fake that records each request: no network.
 */
class PendingSealedWiringTest {

    companion object {
        private const val BASE = "https://server.test"
        private const val TOKEN = "token-a"
        private const val LIST = "[{\"id\":\"0f9c4d1e-6a2b-4c3d-9e8f-1a2b3c4d5e6f\",\"sealed_box\":\"AAAA\",\"created_at\":\"t\"}]"
    }

    private fun session(base: String = BASE): AddressedSession =
        AddressedSession(base, AuthSession("u1", "user", TOKEN, UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L))

    private class FakeTransport : HttpTransport {
        val requests = mutableListOf<CallRequest>()
        var reply: BytesReply = BytesReply(200, LIST.toByteArray(Charsets.UTF_8))
        var sendThrows: IOException? = null

        override fun send(request: CallRequest): BytesReply {
            requests.add(request)
            sendThrows?.let { throw it }
            return reply
        }

        override fun open(request: CallRequest): dev.breaker.dictation.http.StreamReply =
            throw UnsupportedOperationException("open is not used by the pending-sealed wiring")
    }

    private fun wired(transport: FakeTransport, supplier: () -> AddressedSession? = { session() }) =
        pendingSealedTransport(true, { BASE }, supplier, transport)!!

    @Test
    fun `with sync off there is no pending transport`() {
        assertNull("android_app: a build where sync is not allowed must have no pending-sealed fetch",
            pendingSealedTransport(false, { BASE }, { session() }, FakeTransport()))
    }

    @Test
    fun `the fetch is one GET of the pending-sealed route with the bearer and no body`() {
        val transport = FakeTransport()
        wired(transport).fetch()
        val request = transport.requests.single()
        assertEquals(CallMethod.GET, request.method)
        assertEquals("android_app: the fetch must go to the pending-sealed route", "$BASE/v1/sync/pending-sealed", request.url)
        assertEquals(listOf("Authorization" to "Bearer $TOKEN"), request.headers)
        assertNull(request.body)
    }

    @Test
    fun `the fetch uses the sync connect and read limits and the 8 MiB reply cap`() {
        val transport = FakeTransport()
        wired(transport).fetch()
        val limits = transport.requests.single().limits
        assertEquals(10_000, limits.connectTimeoutMs)
        assertEquals(30_000, limits.readTimeoutMs)
        assertEquals("android_app: the reply cap must match the decoder's 8 MiB body cap", 8_388_608L, limits.maxReplyBytes)
    }

    @Test
    fun `a 200 list is passed through exactly as received`() {
        val result = wired(FakeTransport()).fetch()
        assertTrue(result is PullTransportResult.Answered)
        result as PullTransportResult.Answered
        assertEquals(200, result.status)
        assertEquals(LIST, result.body)
    }

    @Test
    fun `any other status is passed through for the conversion to judge`() {
        for (status in listOf(401, 403, 404, 429, 500, 503)) {
            val transport = FakeTransport().apply { reply = BytesReply(status, ByteArray(0)) }
            val result = wired(transport).fetch()
            assertEquals("android_app: status $status must be passed through", status, (result as PullTransportResult.Answered).status)
        }
    }

    @Test
    fun `a connection failure answers Unreachable and never throws`() {
        val transport = FakeTransport().apply { sendThrows = IOException("down") }
        assertSame(PullTransportResult.Unreachable, wired(transport).fetch())
    }

    @Test
    fun `no session means no request and Unreachable`() {
        val transport = FakeTransport()
        assertSame(PullTransportResult.Unreachable, wired(transport) { null }.fetch())
        assertTrue("android_app: no session must send nothing", transport.requests.isEmpty())
    }
}
