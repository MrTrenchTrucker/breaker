package dev.breaker.dictation.ui.screen.completereset

import org.junit.Assert.assertEquals
import org.junit.Test

class CompleteResetTextsTest {

    @Test
    fun `the screen title reads Complete a reset`() {
        assertEquals("Complete a reset", CompleteResetTexts.TITLE)
    }

    @Test
    fun `the four box captions and the submit control read as the words file gives them`() {
        assertEquals("Username", CompleteResetTexts.USERNAME_LABEL)
        assertEquals("Reset code", CompleteResetTexts.CODE_LABEL)
        assertEquals("New password", CompleteResetTexts.NEW_LABEL)
        assertEquals("New password again", CompleteResetTexts.AGAIN_LABEL)
        assertEquals("Complete reset", CompleteResetTexts.SUBMIT)
    }

    @Test
    fun `the busy, mismatch and done lines read as the words file gives them`() {
        assertEquals("Completing the reset. This takes a few seconds.", CompleteResetTexts.BUSY)
        assertEquals("The two new passwords are not the same.", CompleteResetTexts.MISMATCH)
        assertEquals("Your password is reset, and you are signed in.", CompleteResetTexts.DONE)
    }
}
