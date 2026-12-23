package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.LostResultsNotAccepted
import dev.breaker.dictation.ui.ChangePasswordControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The submit handler while agent results cannot be saved: the question, its two answers, and the copies of the
 * passwords it keeps. The blocks run when the test says so, on the calling thread.
 */
class WaitingCopiesQuestionHandlerTest {

    private val events = mutableListOf<String>()
    private val blocks = mutableListOf<() -> Unit>()
    private val seen = mutableListOf<String>()
    private val anotherRunning = "failed:Another password change is still running. Wait a moment, then try again."
    private var losses = 2
    private val inFlight = ChangeInFlight()
    private var refusal: Throwable? = null
    private var anyway: (() -> Unit)? = null
    private var leave: (() -> Unit)? = null

    private open inner class Quiet : ChangePasswordControl {
        override fun refresh() = Unit
        override fun busy() = Unit
        override fun held() = Unit
        override fun done() {
            events += "done"
        }
        override fun done(lostResults: Int) {
            events += "done:$lostResults"
        }
        override fun wrongCurrent() = Unit
        override fun signInAgain() = Unit
        override fun failed(line: String?) {
            events += "failed:$line"
        }
    }

    private inner class Asking : Quiet() {
        override fun askLostResults(lostResults: Int, anyway: () -> Unit, leave: () -> Unit) {
            events += "ask:$lostResults"
            this@WaitingCopiesQuestionHandlerTest.anyway = anyway
            this@WaitingCopiesQuestionHandlerTest.leave = leave
        }
    }

    /** Stops like the service does while [losses] is above the accepted number, and wipes what it is given. */
    private val changer = object : PasswordChanger {
        override fun change(current: CharArray, replacement: CharArray): Int? = changeAccepting(current, replacement, 0)

        override fun changeAccepting(current: CharArray, replacement: CharArray, acceptedLosses: Int): Int? {
            seen += "${String(current)}/${String(replacement)}/$acceptedLosses"
            current.fill('\u0000')
            replacement.fill('\u0000')
            if (losses > acceptedLosses) throw LostResultsNotAccepted(losses)
            return 2
        }
    }

    /** A handler as each build of the activity makes it: its own, over the one guard. */
    private fun newHandler() = ChangePasswordSubmitHandler(
        changer,
        finish = { events += "finish" },
        main = object : MainPost {
            override fun post(block: () -> Unit) = block()
        },
        background = object : Background {
            override fun submit(block: () -> Unit) {
                refusal?.let { throw it }
                blocks += block
            }
        },
        inFlight = inFlight,
        lost = { losses },
    )

    private val handler = newHandler()

    private fun runNext() = blocks.removeAt(0).invoke()

    private fun submit() = handler.submit("old".toCharArray(), "new".toCharArray())

    private fun submitAndRun() {
        submit()
        runNext()
    }

    /** The two arrays of the copies the handler keeps, or null when it keeps none. */
    private fun kept(): List<CharArray>? {
        val field = ChangePasswordSubmitHandler::class.java.getDeclaredField("held").apply { isAccessible = true }
        val spare = field.get(handler) ?: return null
        return listOf("current", "replacement").map { name ->
            spare.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(spare) as CharArray
        }
    }

    private fun assertZeroedAndDropped(arrays: List<CharArray>) {
        assertTrue("a kept array is not zeroed", arrays.all { array -> array.all { it == '\u0000' } })
        assertNull("the copies are held", kept())
    }

    private fun asked(): List<CharArray> {
        handler.control = Asking()
        submitAndRun()
        return kept()!!
    }

    @Test
    fun `a count asks with that count, keeps both passwords and runs no finish`() {
        val arrays = asked()

        assertEquals(listOf("ask:2"), events)
        assertEquals(listOf("old", "new"), arrays.map { String(it) })
    }

    @Test
    fun `leaving it zeroes the copies and runs nothing`() {
        val arrays = asked()
        leave!!()

        assertZeroedAndDropped(arrays)
        assertTrue(blocks.isEmpty())
        anyway!!()
        assertTrue("an answer after leaving ran the change", blocks.isEmpty())
    }

    @Test
    fun `a new submit zeroes the copies`() {
        val arrays = asked()
        submit()

        assertZeroedAndDropped(arrays)
    }

    @Test
    fun `closing the screen zeroes the copies`() {
        val arrays = asked()
        handler.control = null

        assertZeroedAndDropped(arrays)
    }

    @Test
    fun `replacing the control zeroes the copies`() {
        val arrays = asked()
        handler.control = Asking()

        assertZeroedAndDropped(arrays)
    }

    @Test
    fun `a control that cannot ask leaves it and keeps nothing`() {
        handler.control = Quiet()
        submitAndRun()

        assertNull(kept())
        assertTrue(events.isEmpty())
    }

    @Test
    fun `anyway runs the same passwords with the count, then zeroes them and finishes`() {
        val arrays = asked()
        anyway!!()
        runNext()

        assertEquals(listOf("old/new/0", "old/new/2"), seen)
        assertEquals(listOf("ask:2", "done:2", "finish"), events)
        assertZeroedAndDropped(arrays)
    }

    @Test
    fun `a grown count asks again with the new number`() {
        asked()
        losses = 3
        anyway!!()
        runNext()

        assertEquals(listOf("ask:2", "ask:3"), events)
        assertEquals(listOf("old", "new"), kept()!!.map { String(it) })
    }

    @Test
    fun `a second submit while a run is going zeroes its arrays, sends nothing and says so`() {
        handler.control = Asking()
        submit()
        val current = "other".toCharArray()
        val replacement = "words".toCharArray()
        handler.submit(current, replacement)

        assertEquals(1, blocks.size)
        assertTrue((current + replacement).all { it == '\u0000' })
        assertEquals(listOf(anotherRunning), events)
    }

    @Test
    fun `the end of a change never reaches a screen opened after it is sent`() {
        losses = 0
        handler.control = Asking()
        submit()
        handler.control = null
        handler.control = Asking()
        handler.submit("old".toCharArray(), "other".toCharArray())
        runNext()

        assertEquals("only the first change is sent", listOf("old/new/0"), seen)
        assertEquals("the new screen is told no end of a change", listOf(anotherRunning, "finish"), events)
    }

    @Test
    fun `a screen opened after a change is sent can submit once that change has ended`() {
        losses = 0
        handler.control = Asking()
        submit()
        handler.control = Asking()
        runNext()
        handler.submit("new".toCharArray(), "other".toCharArray())
        runNext()

        assertEquals(listOf("old/new/0", "new/other/0"), seen)
        assertEquals(listOf("finish", "done", "finish"), events)
    }

    @Test
    fun `an activity built again while a change runs sends no second one and says so`() {
        losses = 0
        handler.control = Asking()
        submit()
        val rebuilt = newHandler().apply { control = Asking() }
        rebuilt.submit("old".toCharArray(), "other".toCharArray())
        assertEquals("a second change is sent", 1, blocks.size)
        assertEquals(listOf(anotherRunning), events)

        runNext()
        rebuilt.submit("new".toCharArray(), "other".toCharArray())
        runNext()
        assertEquals(listOf("old/new/0", "new/other/0"), seen)
    }

    @Test
    fun `a submit that cannot start zeroes its arrays and the next one runs`() {
        handler.control = Asking()
        refusal = OutOfMemoryError("no thread")
        val current = "old".toCharArray()
        val replacement = "new".toCharArray()
        assertThrows(OutOfMemoryError::class.java) { handler.submit(current, replacement) }
        assertTrue("a typed array is not zeroed", (current + replacement).all { it == '\u0000' })

        refusal = null
        submit()
        assertEquals("the next submit is refused", 1, blocks.size)
    }

    @Test
    fun `an anyway that cannot start zeroes the copies`() {
        val arrays = asked()
        refusal = OutOfMemoryError("no thread")
        assertThrows(OutOfMemoryError::class.java) { anyway!!() }

        assertZeroedAndDropped(arrays)
    }

    @Test
    fun `a second anyway while its run is going does nothing`() {
        asked()
        anyway!!()
        anyway!!()

        assertEquals(1, blocks.size)
    }

    @Test
    fun `a count that arrives after the screen closed is not asked and nothing is kept`() {
        handler.control = Asking()
        submit()
        handler.control = null
        runNext()

        assertTrue(events.isEmpty())
        assertNull(kept())
    }

    @Test
    fun `a count that arrives for a replaced screen tells the new one nothing and keeps nothing`() {
        handler.control = Asking()
        submit()
        handler.control = Asking()
        runNext()

        assertTrue(events.isEmpty())
        assertNull(kept())
    }
}
