package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.ui.CompleteResetControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The reset submit handler over fake parts: a completer that records what it was given, a control that records each
 * answer in order (a done answer also records what the session-live state says at that moment), an inline main post
 * that records its own calls, and a single-thread background that runs the block and returns after it ran.
 */
class ResetSubmitHandlerTest {

    /** A control that records each answer in order; the done answer records the live state as it is at that moment. */
    private class RstControl(private val events: MutableList<String>, private val live: SessionLiveState) : CompleteResetControl {
        override fun refresh() {
            events += "refresh"
        }

        override fun busy() {
            events += "busy"
        }

        override fun done() {
            events += "done live=" + live.liveNow()
        }

        override fun failed(line: String?) {
            events += "failed:$line"
        }
    }

    /** A completer that records the values it was given at the call, then runs the action. */
    private class RstCompleter(private val action: () -> Unit) : ResetCompleter {
        @Volatile var seenUsername: String? = null
        @Volatile var seenCode: CharArray? = null
        @Volatile var seenCodeText: String? = null
        @Volatile var seenReplacementText: String? = null
        @Volatile var ranOn: Thread? = null

        override fun complete(username: String, resetCode: CharArray, replacement: CharArray) {
            seenUsername = username
            seenCode = resetCode
            seenCodeText = String(resetCode)
            seenReplacementText = String(replacement)
            ranOn = Thread.currentThread()
            action()
        }
    }

    /** A main post that records its own call, then runs the block at once. */
    private class RstInlineMain(private val events: MutableList<String>) : MainPost {
        override fun post(block: () -> Unit) {
            events += "post"
            block()
        }
    }

    /** One single-thread executor as the background; returns after the block ran. */
    private class RstWorkerBackground : Background {
        private val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "reset-submit-test").apply { isDaemon = true } }

        override fun submit(block: () -> Unit) {
            val done = CountDownLatch(1)
            ex.execute {
                try {
                    block()
                } finally {
                    done.countDown()
                }
            }
            check(done.await(5_000, TimeUnit.MILLISECONDS)) { "the submitted block did not finish in 5 s" }
        }
    }

    /** The parts of one submit: the events in order, the completer, the session-live state and the handler. */
    private class RstRun(
        val events: MutableList<String>,
        val completer: RstCompleter,
        val live: SessionLiveState,
        val handler: ResetSubmitHandler,
    )

    private fun build(action: () -> Unit = {}, liveAtStart: Boolean = false, withControl: Boolean = true): RstRun {
        val events = mutableListOf<String>()
        val live = SessionLiveState(liveAtStart)
        val completer = RstCompleter(action)
        val handler = ResetSubmitHandler(completer, live, RstInlineMain(events), RstWorkerBackground())
        if (withControl) handler.control = RstControl(events, live)
        return RstRun(events, completer, live, handler)
    }

    private fun charsOf(text: String): CharArray = text.toCharArray()

    private fun allZero(chars: CharArray): Boolean = chars.all { it == '\u0000' }

    @Test
    fun `a done reset sets the session live before the control is told done`() {
        val run = build()
        run.handler.submit("ada", charsOf("code"), charsOf("pass"))

        assertEquals(listOf("post", "done live=true"), run.events)
        assertTrue(run.live.liveNow())
    }

    @Test
    fun `a failed reset answers failed with its own line and leaves the session live state alone`() {
        val failure = AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        val run = build(action = { throw failure }, liveAtStart = false)
        run.handler.submit("ada", charsOf("code"), charsOf("pass"))

        assertEquals(listOf("post", "failed:${failure.message}"), run.events)
        assertFalse(run.live.liveNow())
    }

    @Test
    fun `the reset code and the new password are zeroed after a done reset`() {
        val run = build()
        val code = charsOf("code")
        val replacement = charsOf("pass")
        run.handler.submit("ada", code, replacement)

        assertTrue("reset code array must be zero after a done reset", allZero(code))
        assertTrue("new password array must be zero after a done reset", allZero(replacement))
    }

    @Test
    fun `the reset code and the new password are zeroed after a failed reset`() {
        val failure = AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        val run = build(action = { throw failure })
        val code = charsOf("code")
        val replacement = charsOf("pass")
        run.handler.submit("ada", code, replacement)

        assertTrue("reset code array must be zero after a failed reset", allZero(code))
        assertTrue("new password array must be zero after a failed reset", allZero(replacement))
    }

    @Test
    fun `the reset code and the new password are zeroed when the completer throws`() {
        val run = build(action = { throw IllegalStateException("reset broke") })
        val code = charsOf("code")
        val replacement = charsOf("pass")
        run.handler.submit("ada", code, replacement)

        assertTrue("reset code array must be zero when the completer throws", allZero(code))
        assertTrue("new password array must be zero when the completer throws", allZero(replacement))
        assertEquals(listOf("post", "failed:null"), run.events)
    }

    @Test
    fun `the username is handed through and the completer gets the same reset code instance with its characters`() {
        val run = build()
        val code = charsOf("code")
        run.handler.submit("ada", code, charsOf("pass"))

        assertEquals("ada", run.completer.seenUsername)
        assertEquals("code", run.completer.seenCodeText)
        assertEquals("pass", run.completer.seenReplacementText)
        assertSame("the completer must get the same reset code instance", code, run.completer.seenCode)
    }

    @Test
    fun `the reset runs off the calling thread`() {
        val run = build()
        run.handler.submit("ada", charsOf("code"), charsOf("pass"))

        val ran = run.completer.ranOn
        assertTrue("the background must have run the completer", ran != null)
        assertNotEquals(Thread.currentThread(), ran)
    }

    @Test
    fun `a done reset with no control open still sets the session live and does not crash`() {
        val run = build(withControl = false)
        run.handler.submit("ada", charsOf("code"), charsOf("pass"))

        assertEquals(listOf("post"), run.events)
        assertTrue(run.live.liveNow())
    }
}
