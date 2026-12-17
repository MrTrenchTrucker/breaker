package dev.breaker.dictation.ui.screen.completereset

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CompleteResetIntentHandlerTest {

    /** Checks each character of [array] is the NUL character, one entry at a time. */
    private fun assertZero(array: CharArray) {
        for (index in array.indices) {
            assertEquals('\u0000', array[index])
        }
    }

    @Test
    fun `a new handler is idle with no line`() {
        val handler = CompleteResetIntentHandler { _, _, _ -> }
        assertEquals(CompleteResetState.Idle, handler.current())
        assertNull(handler.current().line())
    }

    @Test
    fun `a mismatch of the same length is not submitted and shows the mismatch line`() {
        var calls = 0
        val handler = CompleteResetIntentHandler { _, _, _ -> calls++ }
        handler.submit("fixture-user", "reset-code".toCharArray(), "abcdefgh".toCharArray(), "abcdefgX".toCharArray())
        assertEquals(0, calls)
        assertEquals(CompleteResetState.Mismatch, handler.current())
        assertEquals(CompleteResetTexts.MISMATCH, handler.current().line())
    }

    @Test
    fun `a mismatch of different length is not submitted`() {
        var calls = 0
        val handler = CompleteResetIntentHandler { _, _, _ -> calls++ }
        handler.submit("fixture-user", "reset-code".toCharArray(), "abcdefgh".toCharArray(), "abcdefg".toCharArray())
        assertEquals(0, calls)
        assertEquals(CompleteResetState.Mismatch, handler.current())
    }

    @Test
    fun `the arrays are zero after a mismatch`() {
        val handler = CompleteResetIntentHandler { _, _, _ -> }
        val code = "reset-code".toCharArray()
        val replacement = "abcdefgh".toCharArray()
        val again = "abcdefgX".toCharArray()
        handler.submit("fixture-user", code, replacement, again)
        assertZero(code)
        assertZero(replacement)
        assertZero(again)
    }

    @Test
    fun `the callback gets its own copies and the typed user name`() {
        var calls = 0
        var gotName: String? = null
        var gotCode: CharArray? = null
        var gotReplacement: CharArray? = null
        val handler = CompleteResetIntentHandler { username, code, replacement ->
            calls++
            gotName = username
            gotCode = code
            gotReplacement = replacement
        }
        val code = "reset-code".toCharArray()
        val replacement = "fixture-only-xyz".toCharArray()
        val again = "fixture-only-xyz".toCharArray()
        handler.submit("fixture-user", code, replacement, again)
        assertEquals(1, calls)
        assertEquals("fixture-user", gotName)
        assertZero(code)
        assertZero(replacement)
        assertZero(again)
        assertNotSame(code, checkNotNull(gotCode))
        assertNotSame(replacement, checkNotNull(gotReplacement))
        assertEquals("reset-code", String(checkNotNull(gotCode)))
        assertEquals("fixture-only-xyz", String(checkNotNull(gotReplacement)))
    }

    @Test
    fun `the arrays are zero when the callback throws and the failure is rethrown`() {
        var gotCode: CharArray? = null
        var gotReplacement: CharArray? = null
        val handler = CompleteResetIntentHandler { _, code, replacement ->
            gotCode = code
            gotReplacement = replacement
            throw IllegalStateException("fixture failure")
        }
        val code = "reset-code".toCharArray()
        val replacement = "fixture-only-xyz".toCharArray()
        val again = "fixture-only-xyz".toCharArray()
        assertThrows(IllegalStateException::class.java) { handler.submit("fixture-user", code, replacement, again) }
        assertZero(code)
        assertZero(replacement)
        assertZero(again)
        assertZero(checkNotNull(gotCode))
        assertZero(checkNotNull(gotReplacement))
    }

    @Test
    fun `a busy reset blocks a second submit`() {
        var calls = 0
        val handler = CompleteResetIntentHandler { _, _, _ -> calls++ }
        handler.submit("fixture-user", "reset-one".toCharArray(), "fixture-only-xyz".toCharArray(), "fixture-only-xyz".toCharArray())
        assertEquals(1, calls)
        assertEquals(CompleteResetState.Busy, handler.current())
        val code = "reset-two".toCharArray()
        val replacement = "other-fixture-xyz".toCharArray()
        val again = "other-fixture-xyz".toCharArray()
        val state = handler.submit("fixture-user", code, replacement, again)
        assertEquals(1, calls)
        assertEquals(CompleteResetState.Busy, state)
        assertZero(code)
        assertZero(replacement)
        assertZero(again)
    }

    @Test
    fun `the busy line is shown after a good submit`() {
        val handler = CompleteResetIntentHandler { _, _, _ -> }
        handler.submit("fixture-user", "reset-code".toCharArray(), "fixture-only-xyz".toCharArray(), "fixture-only-xyz".toCharArray())
        assertEquals(CompleteResetState.Busy, handler.current())
        assertEquals(CompleteResetTexts.BUSY, handler.current().line())
    }

    @Test
    fun `busy, done and failed move the state and its line`() {
        val handler = CompleteResetIntentHandler { _, _, _ -> }
        assertEquals(CompleteResetState.Busy, handler.busy())
        assertEquals(CompleteResetTexts.BUSY, handler.current().line())
        assertEquals(CompleteResetState.Done, handler.done())
        assertEquals(CompleteResetTexts.DONE, handler.current().line())
        assertEquals(CompleteResetState.Failed("x"), handler.failed("x"))
        assertEquals("x", handler.current().line())
        assertEquals(CompleteResetState.Idle, handler.failed(null))
        assertNull(handler.current().line())
    }

    @Test
    fun `refresh keeps the state it was given`() {
        val handler = CompleteResetIntentHandler { _, _, _ -> }
        handler.busy()
        assertEquals(CompleteResetState.Busy, handler.refresh())
        assertEquals(CompleteResetState.Busy, handler.current())
    }
}
