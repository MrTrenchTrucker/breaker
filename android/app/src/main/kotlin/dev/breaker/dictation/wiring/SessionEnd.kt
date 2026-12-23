package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import java.lang.ref.WeakReference

/** Whether [other] is this same session: the same address and the same token. A new sign-in gets a new token. */
internal fun AddressedSession.isSameAs(other: AddressedSession): Boolean =
    base == other.base && session.token == other.session.token

/**
 * Ends the signed-in look of the phone when the server refuses a session. It changes the live flag and nothing
 * else: the stored session, the account keys and the sync queue stay as they are. The waiting takes stay on the
 * phone, Home names them, and Settings offers the sign-in.
 *
 * [refused] runs on the calling thread, which is a sync thread. It reads the sign-in turn first and the stored
 * session second. A sign-in stores its session before it sets the flag live, so a sign-in that ends between the
 * reads is seen as another session, and one that ends after them is seen as another turn on the main thread.
 * Either way the sign-in wins and the late refusal does nothing.
 */
internal class SessionEnder(
    private val current: () -> AddressedSession?,
    private val state: () -> SessionLiveState,
    private val main: MainPost,
    private val redraw: () -> Unit,
) {
    /** The server refused [used]. Never throws; does nothing when [used] is not the session stored at this moment. */
    fun refused(used: AddressedSession) {
        try {
            val live = state()
            val turn = live.liveTurn()
            val stored = current() ?: return
            if (!stored.isSameAs(used)) return
            main.post { end(live, turn) }
        } catch (ignored: Exception) {
            // Silent on purpose: the next refused call tells it again.
        }
    }

    /** On the main thread. */
    private fun end(live: SessionLiveState, turn: Int) {
        if (live.liveTurn() != turn || !live.liveNow()) return
        live.setLive(false)
        try {
            redraw()
        } catch (ignored: Exception) {
            // The flag is set; Home reads it at its next drawing.
        }
    }
}

/**
 * A screen of the front activity, Home or Settings, held weakly, so the sync side can ask it to draw again. The drawing
 * function gets the target as its argument: it must not capture the activity itself, because this object holds the
 * function strongly. The last target attached wins. Main-thread only.
 */
internal class HomeRedraw {
    private var held: Held<*>? = null

    /** Remembers [target] weakly together with [redraw]; an earlier target is forgotten. */
    fun <T : Any> attach(target: T, redraw: (T) -> Unit) {
        held = Held(WeakReference(target), redraw)
    }

    /** Draws the attached target again; does nothing when there is none or when it is gone. */
    fun redraw() {
        held?.draw()
    }

    private class Held<T : Any>(private val target: WeakReference<T>, private val redraw: (T) -> Unit) {
        fun draw() {
            val shown = target.get() ?: return
            redraw(shown)
        }
    }
}

/**
 * Tells [onRefused] that the server refused [used], when [status] is 401 and for no other status. A callback that
 * throws changes nothing for the caller.
 */
internal fun tellRefused(status: Int, used: AddressedSession, onRefused: (AddressedSession) -> Unit) {
    if (status != 401) return
    try {
        onRefused(used)
    } catch (ignored: Exception) {
        // The outcome of the call is the same with or without the callback.
    }
}
