package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.sync.PullRequest
import dev.breaker.dictation.sync.PullTransportResult
import dev.breaker.dictation.sync.UploadOutcome
import dev.breaker.shared.api.SyncPush
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** One sync run uses the session it began with; a sign-in during the run stops it. */
class SyncRunSessionTest {

    private val base = "https://server.test"
    private val rowId = "0f9c4d1e-6a2b-4c3d-" + "9e8f-1a2b3c4d5e6f"
    private val limits = CallLimits(10_000, 30_000, 1_048_576L)
    private val first = session("tok-first", 1L)
    private val second = session("tok-second", 2L)

    private var stored: AddressedSession? = first
    private var marker = false
    private val run = SyncRunSession({ stored }, { marker })
    private val wire = Wire()
    private val uploader = SyncHttpUploader(wire, limits, run::session)
    private val pull = run.guardPull(PullHttpTransport(wire, limits, run::session))

    private fun session(token: String, accountId: Long, at: String = base): AddressedSession =
        AddressedSession(at, AuthSession("u$accountId", "user", token, UserRole.USER, setOf(TokenScope.TRANSCRIBE), accountId))

    /** Keeps every request; answers a GET with 200 and everything else with 204. No network. */
    private class Wire : HttpTransport {
        val requests = mutableListOf<CallRequest>()

        /** Runs while a request is on its way. */
        var onSend: () -> Unit = {}

        override fun send(request: CallRequest): BytesReply {
            requests += request
            onSend()
            return BytesReply(if (request.method == CallMethod.GET) 200 else 204, "page".toByteArray(Charsets.UTF_8))
        }

        override fun open(request: CallRequest): StreamReply = throw UnsupportedOperationException("not used")

        fun bearers(): List<String> = requests.map { sent -> sent.headers.first { it.first == "Authorization" }.second }
    }

    private fun push(): SyncPush = SyncPush(rowId, 1, "sealed", null)

    /** A pull request; only the sync module can build one, so the private constructor is opened here. */
    private fun page(since: String?): PullRequest =
        PullRequest::class.java.getDeclaredConstructor(String::class.java).apply { isAccessible = true }.newInstance(since)

    @Test
    fun `a second person who signs in between two pushes gets nothing of the first`() {
        run.begin()
        assertEquals(UploadOutcome.CONFIRMED, uploader.upload(push()))
        stored = second

        assertEquals(UploadOutcome.FAILED, uploader.upload(push()))
        assertEquals(UploadOutcome.FAILED, uploader.delete(rowId))
        assertEquals(listOf("Bearer tok-first"), wire.bearers())
    }

    @Test
    fun `a sign-in that starts after the seal stops the push`() {
        run.begin()
        marker = true

        assertEquals(UploadOutcome.FAILED, uploader.upload(push()))
        assertEquals(UploadOutcome.FAILED, uploader.delete(rowId))
        assertTrue("app: nothing may be sent while a sign-in clears", wire.requests.isEmpty())
    }

    @Test
    fun `a second person who signs in between a push and the pull is asked for no page`() {
        run.begin()
        uploader.upload(push())
        stored = second

        val answer = PullHttpTransport(wire, limits, run::session).fetchPath("/v1/transcriptions", "")
        assertSame(PullTransportResult.Unreachable, answer)
        assertEquals(listOf("Bearer tok-first"), wire.bearers())
    }

    @Test
    fun `a second person who signs in between two pages ends the pull`() {
        run.begin()
        assertTrue(pull.fetch(page(null)) is PullTransportResult.Answered)
        stored = second

        assertSame(PullTransportResult.Unreachable, pull.fetch(page("1-1")))
        assertEquals(listOf("Bearer tok-first"), wire.bearers())
    }

    @Test
    fun `a page and a pending list that arrive after a sign-in began are dropped`() {
        val pending = run.guardPending(pendingSealedTransport(true, { base }, run::session, wire)!!)
        run.begin()
        assertTrue("app: the pending list passes while the session holds", pending.fetch() is PullTransportResult.Answered)
        wire.onSend = { marker = true }
        assertSame(PullTransportResult.Unreachable, pull.fetch(page(null)))
        run.end()

        marker = false
        run.begin()
        assertSame(PullTransportResult.Unreachable, pending.fetch())
        assertEquals("app: each of them did go out", 3, wire.requests.size)
    }

    @Test
    fun `a guarded fetch sends nothing for a lost run, whatever session its own supplier gives`() {
        val pending = run.guardPending(pendingSealedTransport(true, { base }, { stored }, wire)!!)
        run.begin()
        stored = second

        assertSame(PullTransportResult.Unreachable, pending.fetch())
        assertTrue(wire.requests.isEmpty())
    }

    @Test
    fun `a run that lost its session stays closed when the first person comes back, and the next run sends`() {
        run.begin()
        stored = second
        assertNull(run.session())
        stored = first
        assertNull("app: the keys may have changed twice, so this run stays closed", run.session())
        run.end()

        run.begin()
        assertEquals(UploadOutcome.CONFIRMED, uploader.upload(push()))
        assertEquals(listOf("Bearer tok-first"), wire.bearers())
    }

    @Test
    fun `a sign-out during a run closes it`() {
        run.begin()
        stored = null
        assertNull(run.session())
    }

    @Test
    fun `the same person with a new token waits for the next run`() {
        run.begin()
        stored = session("tok-new", 1L)
        assertEquals(UploadOutcome.FAILED, uploader.upload(push()))
        run.end()

        run.begin()
        assertEquals(UploadOutcome.CONFIRMED, uploader.upload(push()))
        assertEquals(listOf("Bearer tok-new"), wire.bearers())
    }

    @Test
    fun `the same token at another address closes the run`() {
        run.begin()
        stored = session("tok-first", 1L, "https://other.test")
        assertNull(run.session())
    }

    @Test
    fun `an equal session read afresh keeps the run open`() {
        run.begin()
        stored = session("tok-first", 1L)
        assertSame("app: the run answers the session it kept", first, run.session())
    }

    @Test
    fun `no session is given before a run and after it`() {
        assertNull(run.session())
        run.begin()
        assertSame(first, run.session())
        run.end()
        assertNull(run.session())
    }

    @Test
    fun `a run that begins during a sign-in has no session, also after the sign-in`() {
        marker = true
        run.begin()
        marker = false
        assertNull(run.session())
    }

    /** The sign-in ends right after the first of the reads. Its marker must be the first thing read. */
    @Test
    fun `a sign-in that ends between the reads does not hand out the first session`() {
        var racing = false
        fun endSignIn() {
            if (racing) {
                stored = second
                marker = false
            }
        }
        val subject = SyncRunSession({ stored.also { endSignIn() } }, { marker.also { endSignIn() } })
        subject.begin()
        marker = true
        racing = true

        assertNull(subject.session())
    }

    @Test
    fun `a session that cannot be read is no session and no exception`() {
        var broken = true
        val subject = SyncRunSession({ if (broken) throw IllegalStateException("app: no address") else first }, { false })
        subject.begin()
        assertNull(subject.session())
        subject.end()

        broken = false
        subject.begin()
        assertSame(first, subject.session())
        broken = true
        assertNull(subject.session())
    }

    /** The app's own guard and marker file, with the session stored last as the sign-in does. */
    @Test
    fun `a sign-in of another person closes the run from the first clear step on`() {
        val dir = Files.createTempDirectory("run").toFile()
        try {
            val markers = ClearMarkers(dir)
            val subject = SyncRunSession({ stored }, markers::signInClearMarkerIsSet)
            var atFirstClear: AddressedSession? = first
            val guard = localAccountChangeGuard(dir, markers, { atFirstClear = subject.session() }, {}, {}, {}, {})
            subject.begin()
            assertSame(first, subject.session())

            guard.beforeStore(2L, PreviousIdentity.Known(1L))
            assertNull("app: the marker is set before the queue is cleared", atFirstClear)
            stored = second
            guard.commit()
            assertNull(subject.session())
            subject.end()

            subject.begin()
            assertSame("app: the next run belongs to the second person", second, subject.session())
        } finally {
            dir.deleteRecursively()
        }
    }
}
