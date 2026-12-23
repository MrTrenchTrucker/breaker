package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.OlderBound
import dev.breaker.dictation.core.port.SyncService
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.sync.PermanentRefusalException
import dev.breaker.dictation.sync.PullTransportResult
import dev.breaker.dictation.sync.UploadOutcome
import dev.breaker.shared.api.SyncPush
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sync calls tell their callback about a 401, with the session of that call, and about nothing else. */
class RefusedCallTest {

    private val base = "https://server.test"
    private val clientId = "0f9c4d1e-6a2b-4c3d-" + "9e8f-1a2b3c4d5e6f"
    private val limits = CallLimits(10_000, 30_000, 1_048_576L)
    private val told = mutableListOf<AddressedSession>()
    private val tell: (AddressedSession) -> Unit = { told += it }
    private val used = session("tok-used")

    private fun session(token: String): AddressedSession =
        AddressedSession(base, AuthSession("u1", "user", token, UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L))

    /** Answers every request with [status] and [body]. No network. */
    private class FixedTransport(private val status: Int, private val body: ByteArray = ByteArray(0)) : HttpTransport {
        override fun send(request: CallRequest): BytesReply = BytesReply(status, body)

        override fun open(request: CallRequest): StreamReply = throw UnsupportedOperationException("not used")
    }

    private class IdleService : SyncService {
        override fun pushPending(): SyncReport = SyncReport(0, 0)
        override fun enqueue(transcription: Transcription) = Unit
        override fun enqueueDelete(clientId: String) = Unit
    }

    private class IdleScheduler : SyncScheduler {
        override fun runSoon(block: () -> Unit) = Unit
        override fun runAfter(delayMs: Long, block: () -> Unit): SyncScheduler.Handle =
            object : SyncScheduler.Handle {
                override fun cancel() = Unit
            }
    }

    private fun push(): SyncPush = SyncPush(clientId, 1, "sealed", null)

    private fun uploader(status: Int, onRefused: (AddressedSession) -> Unit = tell): SyncHttpUploader =
        SyncHttpUploader(FixedTransport(status), limits, { used }, onRefused)

    private fun statusOf(result: PullTransportResult): Int = (result as PullTransportResult.Answered).status

    @Test
    fun `a push answered 401 tells the session of that call once and answers FAILED`() {
        assertEquals(UploadOutcome.FAILED, uploader(401).upload(push()))
        assertSame(used, told.single())
    }

    @Test
    fun `a delete answered 401 tells the session of that call once and answers FAILED`() {
        assertEquals(UploadOutcome.FAILED, uploader(401).delete(clientId))
        assertSame(used, told.single())
    }

    @Test
    fun `the session told is the one of the call, not a later one`() {
        var next = used
        val transport = object : HttpTransport {
            override fun send(request: CallRequest): BytesReply {
                next = session("tok-later")
                return BytesReply(401, ByteArray(0))
            }

            override fun open(request: CallRequest): StreamReply = throw UnsupportedOperationException("not used")
        }
        SyncHttpUploader(transport, limits, { next }, tell).upload(push())
        PullHttpTransport(transport, limits, { next }, tell).fetchPath("/v1/transcriptions", "")
        assertEquals(listOf("tok-used", "tok-later"), told.map { it.session.token })
    }

    @Test
    fun `no other status of a push or a delete tells anything`() {
        for (status in listOf(204, 403, 409, 500)) {
            try {
                uploader(status).upload(push())
            } catch (refusal: PermanentRefusalException) {
                assertEquals(409, status)
            }
            uploader(status).delete(clientId)
        }
        assertTrue("app: only a 401 may be told", told.isEmpty())
    }

    @Test
    fun `a pull and an older read tell a 401 and no other status`() {
        for (status in listOf(200, 403, 404, 500)) {
            PullHttpTransport(FixedTransport(status), limits, { used }, tell).fetchPath("/v1/transcriptions", "")
            OlderRowsTransport(FixedTransport(status), limits, { used }, tell).fetchPath("/v1/transcriptions/older", "")
        }
        assertTrue(told.isEmpty())
        assertEquals(401, statusOf(PullHttpTransport(FixedTransport(401), limits, { used }, tell).fetchPath("/v1/transcriptions", "")))
        assertSame(used, told.single())
        assertEquals(401, statusOf(OlderRowsTransport(FixedTransport(401), limits, { used }, tell).fetchPath("/v1/transcriptions/older", "")))
        assertEquals(2, told.size)
        assertSame(used, told.last())
    }

    @Test
    fun `a 401 whose body is not text is told and stays Unreachable`() {
        val broken = FixedTransport(401, byteArrayOf(0xC3.toByte(), 0x28))
        assertSame(PullTransportResult.Unreachable, PullHttpTransport(broken, limits, { used }, tell).fetchPath("/v1/transcriptions", ""))
        assertSame(PullTransportResult.Unreachable, OlderRowsTransport(broken, limits, { used }, tell).fetchPath("/v1/transcriptions/older", ""))
        assertEquals(2, told.size)
    }

    @Test
    fun `a callback that throws changes no answer`() {
        val failing: (AddressedSession) -> Unit = { throw IOException("no callback") }
        assertEquals(UploadOutcome.FAILED, uploader(401, failing).upload(push()))
        assertEquals(UploadOutcome.FAILED, uploader(401, failing).delete(clientId))
        assertEquals(401, statusOf(PullHttpTransport(FixedTransport(401), limits, { used }, failing).fetchPath("/v1/transcriptions", "")))
        assertEquals(401, statusOf(OlderRowsTransport(FixedTransport(401), limits, { used }, failing).fetchPath("/v1/transcriptions/older", "")))
    }

    @Test
    fun `the pull and the pending-sealed factories pass the callback on`() {
        val refused = FixedTransport(401)
        (pullTransport({ base }, { used }, refused, tell) as PullHttpTransport).fetchPath("/v1/transcriptions", "")
        assertEquals("app: the pull factory must pass the callback", 1, told.size)
        pendingSealedTransport(true, { base }, { used }, refused, tell)!!.fetch()
        assertEquals("app: the pending-sealed factory must pass the callback", 2, told.size)
    }

    @Test
    fun `the sealed sync parts pass the callback to the pending fetch`() {
        val vault = CredentialFileVault(File("no-such-keys"), AesSessionSeal(CREDENTIAL_VAULT_PURPOSE) { error("no key is read here") })
        sealedSyncParts(true, { vault }, { base }, { used }, FixedTransport(401), tell).pending!!.fetch()
        assertSame(used, told.single())
    }

    @Test
    fun `the older-rows factory passes the callback on`() {
        val service = IdleService()
        val worker = SyncWorker(service, InlineBackground, IdleScheduler(), { used.session })
        val older = olderRowsTransport(
            syncOn = true,
            serverUrl = { base },
            addressedSession = { used },
            syncService = service,
            worker = worker,
            transport = FixedTransport(401),
            onRefused = tell,
        )!!
        older.older(OlderBound(1_700_000_100_000L, null))
        assertSame(used, told.single())
    }
}
