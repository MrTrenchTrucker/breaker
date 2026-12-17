package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.ui.ChangePasswordControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The change-password submit handler over fake parts: a changer that records what it was given, a control that
 * records each answer in order, a main post that records its own calls, and a finish that records its run.
 */
class ChangePasswordSubmitHandlerTest {

    /** A control that records each answer in order. */
    private class PwdAnswerControl(private val events: MutableList<String>) : ChangePasswordControl {
        override fun refresh() {
            events += "refresh"
        }

        override fun busy() {
            events += "busy"
        }

        override fun held() {
            events += "held"
        }

        override fun done() {
            events += "done"
        }

        override fun failed(line: String?) {
            events += "failed:$line"
        }

        override fun wrongCurrent() {
            events += "wrongCurrent"
        }

        override fun signInAgain() {
            events += "signInAgain"
        }
    }

    /** A changer that records the characters it was given at the call, then answers or throws. */
    private class PwdChanger(private val answer: Int?, private val throwing: RuntimeException?) : PasswordChanger {
        @Volatile var seenCurrent: String? = null
        @Volatile var seenReplacement: String? = null
        @Volatile var seenCurrentRef: CharArray? = null

        override fun change(current: CharArray, replacement: CharArray): Int? {
            seenCurrent = String(current)
            seenReplacement = String(replacement)
            seenCurrentRef = current
            throwing?.let { throw it }
            return answer
        }
    }

    /** A main post that records its own call, then runs the block at once. */
    private class PwdInlineMain(private val events: MutableList<String>) : MainPost {
        override fun post(block: () -> Unit) {
            events += "post"
            block()
        }
    }

    /** One real single-thread executor as [Background]; records the thread that ran the block; returns after it ran. */
    private class PwdWorkerBackground : Background {
        private val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "change-password-test").apply { isDaemon = true } }

        @Volatile var runOn: Thread? = null

        override fun submit(block: () -> Unit) {
            val done = CountDownLatch(1)
            ex.execute {
                try {
                    runOn = Thread.currentThread()
                    block()
                } finally {
                    done.countDown()
                }
            }
            check(done.await(5_000, TimeUnit.MILLISECONDS)) { "the submitted block did not finish in 5 s" }
        }
    }

    /** The parts of one submit: the events in order, the changer, the background, and the handler. */
    private class PwdRun(
        val events: MutableList<String>,
        val changer: PwdChanger,
        val background: PwdWorkerBackground,
        val handler: ChangePasswordSubmitHandler,
    )

    private fun build(answer: Int?, throwing: RuntimeException? = null, withControl: Boolean = true): PwdRun {
        val events = mutableListOf<String>()
        val changer = PwdChanger(answer, throwing)
        val background = PwdWorkerBackground()
        val handler = ChangePasswordSubmitHandler(
            changer,
            finish = { events += "finish" },
            main = PwdInlineMain(events),
            background = background,
        )
        if (withControl) handler.control = PwdAnswerControl(events)
        return PwdRun(events, changer, background, handler)
    }

    private fun charsOf(text: String): CharArray = text.toCharArray()

    private fun allZero(chars: CharArray): Boolean = chars.all { it == '\u0000' }

    @Test
    fun `a done change answers done once and never held or failed`() {
        val run = build(7)
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(1, run.events.count { it == "done" })
        assertTrue(run.events.none { it == "held" || it.startsWith("failed") })
    }

    @Test
    fun `a done change posts the answer before the finish runs`() {
        val run = build(7)
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(listOf("post", "done", "finish"), run.events)
    }

    @Test
    fun `a done change runs the finish exactly once`() {
        val run = build(7)
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(1, run.events.count { it == "finish" })
    }

    @Test
    fun `a held change answers held and never runs the finish`() {
        val run = build(null, throwing = AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED))
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(listOf("post", "held"), run.events)
    }

    @Test
    fun `a failed change answers failed with its own line and never runs the finish`() {
        val run = build(null, throwing = AuthFailure(AuthFailureReason.SERVER_UNREACHABLE))
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(listOf("post", "failed:The server could not be reached."), run.events)
    }

    @Test
    fun `a change with no stored session answers sign in again and never a failure line`() {
        val run = build(null)
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(listOf("post", "signInAgain"), run.events)
    }

    @Test
    fun `a wrong current password answers wrong current and never runs the finish`() {
        val run = build(null, throwing = AuthFailure(AuthFailureReason.BAD_CREDENTIALS))
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(listOf("post", "wrongCurrent"), run.events)
    }

    @Test
    fun `no session never runs the finish`() {
        val run = build(null)
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(0, run.events.count { it == "finish" })
    }

    @Test
    fun `both arrays are zeroed after a wrong current password`() {
        val run = build(null, throwing = AuthFailure(AuthFailureReason.BAD_CREDENTIALS))
        val current = charsOf("old")
        val replacement = charsOf("new")
        run.handler.submit(current, replacement)

        assertTrue("current array must be zero after a wrong current password", allZero(current))
        assertTrue("replacement array must be zero after a wrong current password", allZero(replacement))
    }

    @Test
    fun `both arrays are zeroed after no stored session`() {
        val run = build(null)
        val current = charsOf("old")
        val replacement = charsOf("new")
        run.handler.submit(current, replacement)

        assertTrue("current array must be zero after no stored session", allZero(current))
        assertTrue("replacement array must be zero after no stored session", allZero(replacement))
    }

    @Test
    fun `both arrays are zeroed after a done change`() {
        val run = build(7)
        val current = charsOf("old")
        val replacement = charsOf("new")
        run.handler.submit(current, replacement)

        assertTrue("current array must be zero after a done change", allZero(current))
        assertTrue("replacement array must be zero after a done change", allZero(replacement))
    }

    @Test
    fun `both arrays are zeroed after a held change`() {
        val run = build(null, throwing = AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED))
        val current = charsOf("old")
        val replacement = charsOf("new")
        run.handler.submit(current, replacement)

        assertTrue("current array must be zero after a held change", allZero(current))
        assertTrue("replacement array must be zero after a held change", allZero(replacement))
    }

    @Test
    fun `both arrays are zeroed after a failed change`() {
        val run = build(null, throwing = AuthFailure(AuthFailureReason.BAD_CREDENTIALS))
        val current = charsOf("old")
        val replacement = charsOf("new")
        run.handler.submit(current, replacement)

        assertTrue("current array must be zero after a failed change", allZero(current))
        assertTrue("replacement array must be zero after a failed change", allZero(replacement))
    }

    @Test
    fun `both arrays are zeroed when the changer throws a runtime exception`() {
        val run = build(null, throwing = IllegalStateException("changer broke"))
        val current = charsOf("old")
        val replacement = charsOf("new")
        run.handler.submit(current, replacement)

        assertTrue("current array must be zero when the changer throws", allZero(current))
        assertTrue("replacement array must be zero when the changer throws", allZero(replacement))
        assertEquals(listOf("post", "failed:null"), run.events)
    }

    @Test
    fun `the changer sees both arrays with their characters, the same current instance`() {
        val run = build(7)
        val current = charsOf("old")
        run.handler.submit(current, charsOf("new"))

        assertEquals("old", run.changer.seenCurrent)
        assertEquals("new", run.changer.seenReplacement)
        assertTrue("the changer must get the same current instance", run.changer.seenCurrentRef === current)
    }

    @Test
    fun `the submit runs the change off the calling thread`() {
        val run = build(7)
        run.handler.submit(charsOf("old"), charsOf("new"))

        val ran = run.background.runOn
        assertTrue("the background must have run the change", ran != null)
        assertNotEquals(Thread.currentThread(), ran)
    }

    @Test
    fun `a done change with no control open does not crash and still runs the finish once`() {
        val run = build(7, withControl = false)
        run.handler.submit(charsOf("old"), charsOf("new"))

        assertEquals(listOf("post", "finish"), run.events)
    }
}
