package dev.breaker.dictation.ui.screen.changepassword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ChangePasswordIntentHandlerTest {

    /** Checks each character of [array] is the NUL character, one entry at a time. */
    private fun assertZero(array: CharArray) {
        for (index in array.indices) {
            assertEquals('\u0000', array[index])
        }
    }

    @Test
    fun `a new handler is idle with no line`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        assertEquals(ChangePasswordState.Idle, handler.current())
        assertNull(handler.current().line())
    }

    @Test
    fun `a mismatch is not submitted and shows the mismatch line`() {
        var calls = 0
        val handler = ChangePasswordIntentHandler { _, _ -> calls++ }
        handler.submit("old-password".toCharArray(), "abcdefgh".toCharArray(), "abcdefgX".toCharArray())
        assertEquals(0, calls)
        assertEquals(ChangePasswordState.Mismatch, handler.current())
        assertEquals(ChangePasswordTexts.MISMATCH, handler.current().line())
    }

    @Test
    fun `a mismatch of different length is a mismatch`() {
        var calls = 0
        val handler = ChangePasswordIntentHandler { _, _ -> calls++ }
        handler.submit("old-password".toCharArray(), "abcdefgh".toCharArray(), "abcdefg".toCharArray())
        assertEquals(0, calls)
        assertEquals(ChangePasswordState.Mismatch, handler.current())
    }

    @Test
    fun `the arrays are zero after a mismatch`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        val current = "old-password".toCharArray()
        val replacement = "abcdefgh".toCharArray()
        val again = "abcdefgX".toCharArray()
        handler.submit(current, replacement, again)
        assertZero(current)
        assertZero(replacement)
        assertZero(again)
    }

    @Test
    fun `the arrays are zero after a good submit and the callback gets its own copies`() {
        var calls = 0
        var gotCurrent: CharArray? = null
        var gotReplacement: CharArray? = null
        val handler = ChangePasswordIntentHandler { current, replacement ->
            calls++
            gotCurrent = current
            gotReplacement = replacement
        }
        val current = "old-password".toCharArray()
        val replacement = "fixture-only-xyz".toCharArray()
        val again = "fixture-only-xyz".toCharArray()
        handler.submit(current, replacement, again)
        assertEquals(1, calls)
        assertZero(current)
        assertZero(replacement)
        assertZero(again)
        assertNotSame(current, checkNotNull(gotCurrent))
        assertNotSame(replacement, checkNotNull(gotReplacement))
        assertEquals("old-password", String(checkNotNull(gotCurrent)))
        assertEquals("fixture-only-xyz", String(checkNotNull(gotReplacement)))
    }

    @Test
    fun `the arrays are zero when the callback throws and the failure is rethrown`() {
        var gotCurrent: CharArray? = null
        var gotReplacement: CharArray? = null
        val handler = ChangePasswordIntentHandler { current, replacement ->
            gotCurrent = current
            gotReplacement = replacement
            throw IllegalStateException("fixture failure")
        }
        val current = "old-password".toCharArray()
        val replacement = "fixture-only-xyz".toCharArray()
        val again = "fixture-only-xyz".toCharArray()
        assertThrows(IllegalStateException::class.java) { handler.submit(current, replacement, again) }
        assertZero(current)
        assertZero(replacement)
        assertZero(again)
        assertZero(checkNotNull(gotCurrent))
        assertZero(checkNotNull(gotReplacement))
    }

    @Test
    fun `a busy change blocks a second submit`() {
        var calls = 0
        val handler = ChangePasswordIntentHandler { _, _ -> calls++ }
        handler.submit("old-password".toCharArray(), "fixture-only-xyz".toCharArray(), "fixture-only-xyz".toCharArray())
        assertEquals(1, calls)
        assertEquals(ChangePasswordState.Busy, handler.current())
        val current = "old-password".toCharArray()
        val replacement = "other-fixture-xyz".toCharArray()
        val again = "other-fixture-xyz".toCharArray()
        val state = handler.submit(current, replacement, again)
        assertEquals(1, calls)
        assertEquals(ChangePasswordState.Busy, state)
        assertZero(current)
        assertZero(replacement)
        assertZero(again)
    }

    @Test
    fun `the busy line is shown after a good submit`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        handler.submit("old-password".toCharArray(), "fixture-only-xyz".toCharArray(), "fixture-only-xyz".toCharArray())
        assertEquals(ChangePasswordState.Busy, handler.current())
        assertEquals(ChangePasswordTexts.BUSY, handler.current().line())
    }

    @Test
    fun `busy, held, done and failed move the state and its line`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        assertEquals(ChangePasswordState.Busy, handler.busy())
        assertEquals(ChangePasswordTexts.BUSY, handler.current().line())
        assertEquals(ChangePasswordState.Held, handler.held())
        assertEquals(ChangePasswordTexts.HELD, handler.current().line())
        assertEquals(ChangePasswordState.Done, handler.done())
        assertEquals(ChangePasswordTexts.DONE, handler.current().line())
        assertEquals(ChangePasswordState.Failed("x"), handler.failed("x"))
        assertEquals("x", handler.current().line())
        assertEquals(ChangePasswordState.Idle, handler.failed(null))
        assertNull(handler.current().line())
    }

    @Test
    fun `wrongCurrent and signInAgain move the state and its line`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        assertEquals(ChangePasswordState.WrongCurrent, handler.wrongCurrent())
        assertEquals(ChangePasswordTexts.WRONG_CURRENT, handler.current().line())
        assertEquals(ChangePasswordState.SignInAgain, handler.signInAgain())
        assertEquals(ChangePasswordTexts.SIGN_IN_AGAIN, handler.current().line())
    }

    @Test
    fun `refresh keeps the state it was given`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        handler.held()
        assertEquals(ChangePasswordState.Held, handler.refresh())
        assertEquals(ChangePasswordState.Held, handler.current())
    }
}
