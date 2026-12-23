package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.PullSink
import dev.breaker.dictation.sync.PendingSealedTransport
import dev.breaker.dictation.sync.PullTransport
import dev.breaker.dictation.sync.PullTransportResult
import dev.breaker.dictation.sync.SyncRunScope
import java.util.concurrent.atomic.AtomicReference

/**
 * The session of one sync run. The run keeps the session it began with, and every request of the run asks
 * [session] for it. A sign-in during the run closes the run: nothing more is sent, the rows stay queued and
 * the next run sends them with the session of that moment.
 *
 * Why no row sealed with the keys of one person goes out with the session of another: a sign-in of
 * another person sets the marker, stores the keys, stores the session and then removes the marker, in this
 * order. The uploader asks [session] after the row is sealed. When the row has the keys of the other
 * person, the marker is set or the other session is stored, and [session] answers null for both.
 *
 * [current] reads the stored session. [signInUnderWay] says whether the sign-in marker is set. A session
 * that cannot be read counts as none. [queueIsOf] says whether the queue belongs to the person of a session; it is asked
 * once, when the run begins, and a run whose answer is no has no session.
 */
internal class SyncRunSession(
    private val current: () -> AddressedSession?,
    private val signInUnderWay: () -> Boolean,
    private val queueIsOf: (AuthSession) -> Boolean = { true },
) : SyncRunScope {

    /** The session of the open run; null with no run open and for a run that has none or lost it. */
    private val kept = AtomicReference<AddressedSession?>(null)

    override fun begin() = kept.set(stored()?.takeIf { queueIsOf(it.session) })

    override fun end() = kept.set(null)

    /**
     * The session the run began with, while the phone holds it and no sign-in is under way. Else null, for the
     * rest of the run, also when the same session comes back: the keys can have changed in between.
     */
    fun session(): AddressedSession? {
        val used = kept.get() ?: return null
        val held = stored()
        if (held != null && held.isSameAs(used)) return used
        kept.compareAndSet(used, null)
        return null
    }

    /** [pull] for this run: a page that arrives after the run lost its session is dropped, not merged. */
    fun guardPull(pull: PullTransport): PullTransport = PullTransport { request -> whileHeld { pull.fetch(request) } }

    /** [pending] for this run, guarded like [guardPull]. */
    fun guardPending(pending: PendingSealedTransport): PendingSealedTransport =
        PendingSealedTransport { whileHeld { pending.fetch() } }

    /**
     * [sink] for this run: a sign-in can clear the history while a page is merged, so each row and each delete asks
     * [session] first. Without one it throws before anything is written. The throw ends the pull before its cursor
     * is saved, and the next run asks for the page again; an answer of false would count as a refused row and go on.
     */
    fun guardSink(sink: PullSink): PullSink = object : PullSink {
        override fun applyRemoteDelete(id: String, deletedAt: Long): Boolean {
            checkHeld()
            return sink.applyRemoteDelete(id, deletedAt)
        }

        override fun applyRemoteRow(row: Transcription): Boolean {
            checkHeld()
            return sink.applyRemoteRow(row)
        }
    }

    private fun checkHeld() = check(session() != null) { "the sync run has no session" }

    private fun whileHeld(fetch: () -> PullTransportResult): PullTransportResult {
        if (session() == null) return PullTransportResult.Unreachable
        val answer = fetch()
        return if (session() == null) PullTransportResult.Unreachable else answer
    }

    /**
     * The marker is read BEFORE the stored session. In the other order a sign-in that ends between the
     * reads would show the session of the first person and no marker.
     */
    private fun stored(): AddressedSession? =
        try {
            if (signInUnderWay()) null else current()
        } catch (e: Exception) {
            null
        }
}
