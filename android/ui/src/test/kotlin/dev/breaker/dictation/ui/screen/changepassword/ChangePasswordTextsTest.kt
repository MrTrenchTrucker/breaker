package dev.breaker.dictation.ui.screen.changepassword

import org.junit.Assert.assertEquals
import org.junit.Test

class ChangePasswordTextsTest {

    @Test
    fun `the title and the submit control both read Change password`() {
        assertEquals("Change password", ChangePasswordTexts.TITLE)
        assertEquals("Change password", ChangePasswordTexts.SUBMIT)
    }

    @Test
    fun `the three box captions read as the words file gives them`() {
        assertEquals("Current password", ChangePasswordTexts.CURRENT_LABEL)
        assertEquals("New password", ChangePasswordTexts.NEW_LABEL)
        assertEquals("New password again", ChangePasswordTexts.AGAIN_LABEL)
    }

    @Test
    fun `the busy, mismatch, held and done lines read as the words file gives them`() {
        assertEquals("Changing your password. This takes a few seconds.", ChangePasswordTexts.BUSY)
        assertEquals("The two new passwords are not the same.", ChangePasswordTexts.MISMATCH)
        assertEquals(
            "Your password could not be changed now. Sign in again, then try once more.",
            ChangePasswordTexts.HELD,
        )
        assertEquals("Your password is changed. Your other devices are signed out.", ChangePasswordTexts.DONE)
    }

    @Test
    fun `the wrong current password line reads as the words file gives it`() {
        assertEquals("The current password was not accepted.", ChangePasswordTexts.WRONG_CURRENT)
    }

    @Test
    fun `the sign in again line reads as the words file gives it`() {
        assertEquals("Sign in again, then try once more.", ChangePasswordTexts.SIGN_IN_AGAIN)
    }
}
