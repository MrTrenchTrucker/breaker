package dev.breaker.dictation.ui.screen.firstrun

import dev.breaker.dictation.ui.screen.onboarding.PlatformStatus
import dev.breaker.dictation.ui.screen.onboarding.SetupIntentHandler
import dev.breaker.dictation.ui.screen.onboarding.SetupScreen
import dev.breaker.dictation.ui.testing.FakeBreakerSwitch
import dev.breaker.dictation.ui.testing.FakeSetupPlatform
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The sentence the download page shows under the bar. It is the app's sentence of now at every report, so the ask or
 * the refusal that ended one try does not stand under the bar of the next one.
 */
class FirstRunSecondTryTest {
    private val ask = "You are on mobile data. Tap Download again to use 489 MB."
    private val refusal = "GitHub cannot be reached right now. Try again later."

    /** The app: it holds the sentence of now, and [sentenceFails] makes the reading of it throw. */
    private var sentence: String? = null
    private var sentenceFails = false
    private var starts = 0
    private val controller = FirstRunController(
        handler = SetupIntentHandler(
            FakeSetupPlatform(PlatformStatus(overlay = false, microphone = false, notifications = false, accessibility = false, sdkInt = 36)),
            FakeBreakerSwitch(false), { false }, { null }, { 0 }, { }, SetupScreen(),
        ),
        modelReady = { false },
        downloadLine = { if (sentenceFails) throw IllegalStateException("the sentence could not be read") else sentence },
        onDownloadModel = { starts++ },
        onFinished = { },
        onDownloadModelId = { starts++ },
    )

    private fun assertPage(moment: String, phase: DownloadPhase, line: String?) {
        val shown = controller.shown().download
        assertEquals("$moment: the phase", phase, shown.phase)
        assertEquals("$moment: the sentence", line, shown.line)
    }

    /** The app tells the page its [line] and then that nothing is loaded yet, as it does for the search and the start. */
    private fun appBegins(line: String?) {
        sentence = line
        controller.downloadProgress(0, 0)
    }

    private fun appEnds(line: String?) {
        sentence = line
        controller.downloadStopped()
    }

    /** One try that ends with [end], then a second [tap], through its search, its start, its progress and its check. */
    private fun secondTryAfter(end: String, tap: () -> Unit) {
        tap()
        appBegins(null)
        appEnds(end)
        assertPage("the first try ended", DownloadPhase.FAILED, end)
        tap()
        assertEquals("the second tap reaches the app", 2, starts)
        appBegins(null)
        assertPage("the source is looked for", DownloadPhase.RUNNING, null)
        appBegins("Downloading from your server.")
        assertPage("the download starts", DownloadPhase.RUNNING, "Downloading from your server.")
        sentence = "12 of 489 MB."
        controller.downloadProgress(12, 489)
        assertPage("the download runs", DownloadPhase.RUNNING, "12 of 489 MB.")
        sentence = "Checking the model."
        controller.downloadChecking()
        assertPage("the file is checked", DownloadPhase.CHECKING, "Checking the model.")
    }

    @Test
    fun `the ask on mobile data is gone once the second tap looks for the source`() = secondTryAfter(ask) { controller.tapModel("small") }

    @Test
    fun `a refusal is gone once the second tap looks for the source`() = secondTryAfter(refusal) { controller.tapModel("small") }

    @Test
    fun `the one download button is answered the same way`() = secondTryAfter(refusal) { controller.tapDownload() }

    @Test
    fun `a sentence that cannot be read keeps the last one and does not stop the bar`() {
        controller.tapModel("small")
        appBegins("Downloading from your server.")
        sentenceFails = true
        controller.downloadProgress(12, 489)
        assertPage("a report", DownloadPhase.RUNNING, "Downloading from your server.")
        assertEquals("the bar moves on", 12 to 489, controller.shown().download.let { it.doneMb to it.totalMb })
        controller.downloadChecking()
        assertPage("the check", DownloadPhase.CHECKING, "Downloading from your server.")
    }
}
