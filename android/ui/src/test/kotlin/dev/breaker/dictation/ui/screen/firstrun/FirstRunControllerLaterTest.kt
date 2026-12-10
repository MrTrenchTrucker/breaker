package dev.breaker.dictation.ui.screen.firstrun

import dev.breaker.dictation.ui.screen.onboarding.PlatformStatus
import dev.breaker.dictation.ui.screen.onboarding.SetupIntentHandler
import dev.breaker.dictation.ui.screen.onboarding.SetupScreen
import dev.breaker.dictation.ui.testing.FakeBreakerSwitch
import dev.breaker.dictation.ui.testing.FakeSetupPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "Later" way out of the model download page (issue #718): offered only when the app gives an
 * onLater, only on the download page; a tap ends the first run once without the model, also while a
 * download runs (the download is left running); with no onLater nothing changes from today.
 */
class FirstRunControllerLaterTest {
    private class Rig(withLater: Boolean, laterThrows: Boolean = false) {
        val platform = FakeSetupPlatform(
            PlatformStatus(overlay = false, microphone = false, notifications = false, accessibility = false, sdkInt = 36),
        )
        var later = 0
        var finished = 0
        var downloads = 0
        val handler = SetupIntentHandler(platform, FakeBreakerSwitch(false), { false }, { null }, { 0 }, { }, SetupScreen())
        val controller = FirstRunController(
            handler = handler,
            modelReady = { false },
            downloadLine = { null },
            onDownloadModel = { downloads++ },
            onFinished = { finished++ },
            onLater = if (withLater) ({ later++; if (laterThrows) throw IllegalStateException("leaving failed") }) else null,
        )

        fun toDownloadPage() = repeat(6) { controller.advance() }
    }

    @Test
    fun `later is offered on the download page when the app gives onLater`() {
        val r = Rig(withLater = true)
        assertFalse("ui: later must not be offered before the download page", r.controller.shown().laterOffered)
        r.toDownloadPage()
        assertEquals(FirstRunPage.DOWNLOAD, r.controller.page)
        assertTrue("ui: later must be offered on the download page", r.controller.shown().laterOffered)
    }

    @Test
    fun `a tap on later ends the first run once without the model`() {
        val r = Rig(withLater = true)
        r.toDownloadPage()
        r.controller.later()
        r.controller.later()
        r.controller.refresh()
        assertEquals("ui: onLater must be called exactly once", 1, r.later)
        assertEquals("ui: onFinished is the model-ready path and must not be called by later", 0, r.finished)
    }

    @Test
    fun `a later tap whose leave throws leaves the run unfinished and the next tap tries again`() {
        val r = Rig(withLater = true, laterThrows = true)
        r.toDownloadPage()
        r.controller.later()
        assertEquals("ui: the throwing tap still called onLater once", 1, r.later)
        r.controller.later()
        assertEquals("ui: the unfinished run lets a second tap call onLater again", 2, r.later)
        assertEquals("ui: the later path never finishes through the model-ready callback", 0, r.finished)
    }

    @Test
    fun `later while a download runs leaves the download alone`() {
        val r = Rig(withLater = true)
        r.toDownloadPage()
        r.controller.tapDownload()
        r.controller.later()
        assertEquals("ui: the download was started once and not again", 1, r.downloads)
        assertEquals("ui: later still ends the first run", 1, r.later)
    }

    @Test
    fun `later does nothing on the other pages`() {
        val r = Rig(withLater = true)
        r.controller.advance()
        r.controller.later()
        assertEquals("ui: later off the download page must do nothing", 0, r.later)
    }

    @Test
    fun `without onLater nothing is offered and a later call does nothing`() {
        val r = Rig(withLater = false)
        r.toDownloadPage()
        assertFalse("ui: later must not be offered without onLater", r.controller.shown().laterOffered)
        r.controller.later()
        assertEquals(0, r.later)
        assertEquals(0, r.finished)
    }

    @Test
    fun `the later words are plain ASCII`() {
        for (text in listOf(FirstRunWords.laterButton(), FirstRunWords.laterWhy())) {
            assertTrue("ui: '$text' is blank", text.isNotBlank())
            assertTrue("ui: '$text' is not ASCII", text.all { it.code in 32..126 })
        }
        assertEquals("Later", FirstRunWords.laterButton())
        assertEquals("Using your own server? You can download this later in Settings.", FirstRunWords.laterWhy())
    }
}
