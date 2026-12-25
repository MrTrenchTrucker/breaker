package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The three moments at which the app's answer to where a model comes from changes: the source is being asked for, so
 * there is none; the download starts, so there is a new one; the download ends, so the new one stays or the old one is
 * back. The app's own sentence about the download changes at the same moments. A screen reads both only when it draws,
 * so each moment has to reach both screens, or an old line stays. The app reports the first two as a progress of
 * nothing, and the end as a stop. Here only the drawing is held, as text, because no JVM test can build a view; that
 * the first run reads the sentence again before it draws is held by FirstRunSecondTryTest. Every edited copy first
 * proves that the text it changes is there exactly once.
 */

private const val FIRST_RUN = "render/FirstRunHostView.kt"
private const val SETTINGS_HOST = "render/SettingsHostView.kt"
private const val SETTINGS_DRAWS = "show(refreshed())}"

/** The body of the member that starts with [header] in the source [text], without comments, strings and spare spaces. */
private fun bodyIn(text: String, header: String): String = pinBodyOf(shaped(withoutCommentsAndStrings(text)), header)

private fun firstRunSearch(text: String): Boolean = bodyIn(text, "override fun downloadProgress(").endsWith("else {draw()}}")

private fun firstRunStart(text: String): Boolean =
    bodyIn(text, "override fun downloadProgress(").contains("live.showProgress(doneMb, totalMb) showLines(live)} else {")

private fun firstRunEnd(text: String): Boolean = bodyIn(text, "override fun downloadStopped(") == "{controller.downloadStopped() draw()}"

private fun firstRunCheck(text: String): Boolean = bodyIn(text, "override fun downloadChecking(") == "{controller.downloadChecking() draw()}"

private fun settingsReport(text: String): Boolean = bodyIn(text, "override fun downloadProgress(").endsWith(SETTINGS_DRAWS)

private fun settingsCheck(text: String): Boolean = bodyIn(text, "override fun downloadChecking(").endsWith(SETTINGS_DRAWS)

private fun settingsEnd(text: String): Boolean = bodyIn(text, "override fun downloadStopped(").endsWith(SETTINGS_DRAWS)

/** Whether a drawing of Settings reads the model rows, and with them the source, anew. */
private fun settingsReads(text: String): Boolean =
    bodyIn(text, "private fun refreshed()").contains("handler.showing(rowNow())") &&
        shaped(withoutCommentsAndStrings(text)).contains("private fun rowNow(): ModelRow = ModelRow(ready = modelReady(), line = downloadLine(), rows = modelRowsNow())")

/** Each moment at which a model's source changes is drawn on the first run and in Settings. */
class ModelSourceMomentsTest {
    private val firstRun = mainSourceOf(FIRST_RUN)
    private val settings = mainSourceOf(SETTINGS_HOST)

    /** Asserts that [rule] holds on [real] and not on the copy in which [old] is replaced by [new]. */
    private fun assertHeld(what: String, real: String, old: String, new: String, rule: (String) -> Boolean) {
        assertTrue("$what: not in the real file", rule(real))
        assertEquals("$what: the text to change is not there exactly once", 1, real.split(old).size - 1)
        assertTrue("$what: the edited copy was not caught", !rule(real.replace(old, new)))
    }

    @Test
    fun `while the source is asked for, both screens are drawn, so an old line goes`() {
        assertHeld("a first run that has no bar yet", firstRun, "} else {\n            draw()\n        }", "}", ::firstRunSearch)
        assertHeld("settings", settings, "setProgress(doneMb, totalMb)\n        show(refreshed())", "setProgress(doneMb, totalMb)", ::settingsReport)
        assertHeld("settings asks again", settings, "        handler.showing(rowNow())\n        handler.showingSignedOut(signedOut())\n        handler.showingServerAddressStatus", "        handler.showingServerAddressStatus", ::settingsReads)
    }

    @Test
    fun `when the download starts, both screens take the new line`() {
        assertHeld("a first run whose bar is there", firstRun, "            showLines(live)\n", "", ::firstRunStart)
        assertHeld("settings", settings, "running = true\n        downloadBar.setProgress(doneMb, totalMb)\n        show(refreshed())", "running = true\n        downloadBar.setProgress(doneMb, totalMb)", ::settingsReport)
        assertHeld("the first run at the check", firstRun, "controller.downloadChecking()\n        draw()", "controller.downloadChecking()", ::firstRunCheck)
        assertHeld("settings at the check", settings, "downloadBar.setChecking()\n        show(refreshed())", "downloadBar.setChecking()", ::settingsCheck)
    }

    @Test
    fun `when the download ends, both screens are drawn, so the line of a failed one goes`() {
        assertHeld("the first run", firstRun, "controller.downloadStopped()\n        draw()", "controller.downloadStopped()", ::firstRunEnd)
        assertHeld("settings", settings, "running = false\n        downloadBar.setProgress(0, 0)\n        show(refreshed())", "running = false\n        downloadBar.setProgress(0, 0)", ::settingsEnd)
    }
}
