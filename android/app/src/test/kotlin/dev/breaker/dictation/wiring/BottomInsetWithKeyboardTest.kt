package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The bottom inset a screen clears is the larger of the system bars and the soft keyboard. The window is
 * edge to edge and does not resize for the keyboard, so a keyboard that is not counted covers the field.
 * One test per branch: the bars taller, the keyboard taller, no keyboard, and both zero.
 */
class BottomInsetWithKeyboardTest {

    @Test
    fun `the system bars are the inset when no keyboard is shown`() {
        assertEquals(48, bottomInsetWithKeyboard(edgeBottom = 48, keyboardBottom = 0))
    }

    @Test
    fun `the keyboard is the inset when it is taller than the bars`() {
        assertEquals(900, bottomInsetWithKeyboard(edgeBottom = 48, keyboardBottom = 900))
    }

    @Test
    fun `the bars are the inset when they are taller than a keyboard that is opening`() {
        assertEquals(48, bottomInsetWithKeyboard(edgeBottom = 48, keyboardBottom = 20))
    }

    @Test
    fun `no bars and no keyboard give no inset`() {
        assertEquals(0, bottomInsetWithKeyboard(edgeBottom = 0, keyboardBottom = 0))
    }
}
