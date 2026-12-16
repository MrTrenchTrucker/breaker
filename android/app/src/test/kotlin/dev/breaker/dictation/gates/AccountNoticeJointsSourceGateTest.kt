package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the account-notice joint that no JVM behaviour test reaches, because it lives in the Android
 * launcher: on resume the launcher gives its Home view to the account notices. The pin is read from
 * the stripped launcher code, so a comment or a string that repeats it does not count. The control
 * removes the pinned text from a copy and requires the pin to find nothing in that copy.
 */
internal class AccountNoticeJointsSourceGateTest {

    private val launcherCode: String =
        AppSourceFiles.strip(AppSourceFiles.launcherCode()).code

    private val noticePin: String =
        "accountNoticeHomeOf(app.compositionRoot).onResume(homeView as? dev.breaker.dictation.ui.HomeControl)"

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    @Test
    fun `the launcher hands its home view to the account notices exactly once`() {
        assertEquals(
            "app: the account notice line must appear exactly once in the launcher code",
            1,
            occurrences(launcherCode, noticePin),
        )
    }

    @Test
    fun `a copy without the notice line reports the pin missing`() {
        val mutant = launcherCode.replace(noticePin, "")
        assertEquals(
            "app: the copy without the account notice line must report the pin missing",
            0,
            occurrences(mutant, noticePin),
        )
    }
}
