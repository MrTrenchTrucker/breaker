package dev.breaker.dictation.ui.screen.firstrun

import dev.breaker.dictation.ui.screen.onboarding.PlatformStatus
import dev.breaker.dictation.ui.screen.onboarding.SetupState
import dev.breaker.dictation.ui.screen.onboarding.SetupTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The restricted-settings help of the accessibility page, as words: which lines it gives and in
 * which order, the note that says when the menu entry shows, and the one page that offers the
 * app info button while the help shows.
 */
class FirstRunRestrictedHelpTest {
    /** A phone state with accessibility given or not, on the given Android version. */
    private fun state(accessibility: Boolean = false, sdkInt: Int = 36) = SetupState(
        status = PlatformStatus(
            overlay = false,
            microphone = false,
            notifications = false,
            accessibility = accessibility,
            sdkInt = sdkInt,
        ),
        switchedOn = false,
        micAskedBefore = false,
    )

    @Test
    fun `the restricted lines are the intro, step one, step two, the note and step three, in that order`() {
        assertEquals(
            listOf(
                SetupTexts.RESTRICTED_INTRO,
                SetupTexts.RESTRICTED_STEP_1,
                SetupTexts.RESTRICTED_STEP_2,
                SetupTexts.RESTRICTED_STEP_2_NOTE,
                SetupTexts.RESTRICTED_STEP_3,
            ),
            FirstRunWords.restrictedLines(state(sdkInt = 33)),
        )
    }

    @Test
    fun `the restricted lines are empty when the help does not show`() {
        assertEquals(emptyList<String>(), FirstRunWords.restrictedLines(state(accessibility = true, sdkInt = 33)))
        assertEquals(emptyList<String>(), FirstRunWords.restrictedLines(state(sdkInt = 32)))
    }

    @Test
    fun `the app info button is offered on the accessibility page only while the help shows`() {
        assertTrue(FirstRunWords.appInfoOffered(FirstRunPage.ACCESSIBILITY, state(sdkInt = 33)))
        assertFalse(FirstRunWords.appInfoOffered(FirstRunPage.ACCESSIBILITY, state(accessibility = true, sdkInt = 33)))
        assertFalse(FirstRunWords.appInfoOffered(FirstRunPage.ACCESSIBILITY, state(sdkInt = 32)))
        for (page in FirstRunPage.entries) {
            if (page != FirstRunPage.ACCESSIBILITY) {
                assertFalse("offered on $page", FirstRunWords.appInfoOffered(page, state(sdkInt = 33)))
            }
        }
    }

    @Test
    fun `the note says the menu entry shows only after step one`() {
        assertEquals("This choice shows up only after you have done step 1.", SetupTexts.RESTRICTED_STEP_2_NOTE)
    }
}
