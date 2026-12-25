package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The voice phrases as the bar of the keyword download: each report goes on to the settings view, and a view that is
 * made while the download runs is told how far it is. A garbage collection cannot be ordered in a test, so the weak
 * hold of the view is pinned in the source.
 */
internal class VoicePhrasesBarTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private var installed = false

    /** Runs while the download is at 5,000,000 bytes. */
    private var midway: () -> Unit = {}

    /** A settings view that writes what it is told, and then throws from the bar calls while [broken] is set. */
    private class FakeSettings(private val broken: Boolean = false) : DownloadControl {
        val told: MutableList<String> = ArrayList()

        override fun refresh() {
            told.add("refresh")
        }

        override fun focusDownload(): Boolean = false

        override fun showPhrases(state: () -> Int, sizeMb: Int, onDownload: () -> Unit) {
            told.add("row")
        }

        override fun phrasesProgress(doneMb: Int, totalMb: Int) = bar("$doneMb of $totalMb")
        override fun phrasesChecking() = bar("checking")
        override fun phrasesStopped() = bar("stopped")

        private fun bar(call: String) {
            told.add(call)
            if (broken) throw IllegalStateException("view broke")
        }
    }

    /** An install that reports 5,000,000 bytes, runs [midway], reports all bytes and puts the model on the phone. */
    private inner class ReportingInstall : ModelInstallPort {
        override fun install(entry: ModelEntry): InstallOutcome = error("app: the form without reports was called")

        override fun install(entry: ModelEntry, onProgress: (received: Long, total: Long) -> Unit): InstallOutcome {
            val total = ModelRegistry.KWS_GIGASPEECH_3M.sizeBytes
            onProgress(5_000_000L, total)
            midway()
            onProgress(total, total)
            installed = true
            return InstallOutcome.Installed
        }
    }

    // The same circle as in the app: the downloader is made first and gets the phrases as a late bar.
    private val downloader: ModelDownloader = keywordDownloaderOver(
        ReportingInstall(), background, main, { false },
        QuietDownloadNotice(KeywordBar.late { phrases }) { main.post { phrases.redraw() } },
    )
    private val phrases: VoicePhrases = VoicePhrases(
        downloader = downloader,
        installed = { installed },
        trained = { false },
        metered = { false },
        quietStart = { downloader.requestDownload(KEYWORD_MODEL_ID) {} },
        onDone = {},
    )

    @Test
    fun `each report goes on to the settings view`() {
        val view = FakeSettings()
        phrases.showOn(view)
        phrases.progress(5, 18)
        phrases.checking()
        phrases.stopped()
        assertEquals("app: the row, then the three calls", listOf("row", "5 of 18", "checking", "stopped"), view.told)
    }

    @Test
    fun `a view made in the middle of a download is told the amount once, after its row`() {
        phrases.progress(0, 0)
        phrases.progress(5, 18)
        val view = FakeSettings()
        phrases.showOn(view)
        assertEquals("app: only the last amount", listOf("row", "5 of 18"), view.told)
    }

    @Test
    fun `a view made right after a new begin is told the begin and not the last amount`() {
        phrases.progress(5, 18)
        phrases.progress(0, 0)
        val view = FakeSettings()
        phrases.showOn(view)
        assertEquals("app: the begin is a report like any other", listOf("row", "0 of 0"), view.told)
    }

    @Test
    fun `a view made during the check is told so`() {
        phrases.progress(17, 18)
        phrases.checking()
        val view = FakeSettings()
        phrases.showOn(view)
        assertEquals("app: the check, not an amount", listOf("row", "checking"), view.told)
    }

    @Test
    fun `a view made while no download runs is told nothing of a bar`() {
        val before = FakeSettings()
        phrases.showOn(before)
        assertEquals("app: no download has run", listOf("row"), before.told)
        phrases.progress(5, 18)
        phrases.stopped()
        val after = FakeSettings()
        phrases.showOn(after)
        assertEquals("app: the download is over", listOf("row"), after.told)
    }

    @Test
    fun `a view that was replaced gets no more calls and the new one gets them`() {
        val old = FakeSettings()
        phrases.showOn(old)
        phrases.progress(5, 18)
        val new = FakeSettings()
        phrases.showOn(new)
        phrases.progress(9, 18)
        phrases.stopped()
        assertEquals("app: the old view hears nothing after the new one", listOf("row", "5 of 18"), old.told)
        assertEquals("app: the new view goes on from the same amount", listOf("row", "5 of 18", "9 of 18", "stopped"), new.told)
    }

    @Test
    fun `a view that draws no download does not take the place of the settings view`() {
        val view = FakeSettings()
        phrases.showOn(view)
        phrases.showOn(Any())
        phrases.progress(5, 18)
        assertEquals("app: the settings view is still told", listOf("row", "5 of 18"), view.told)
    }

    @Test
    fun `a view that throws stops nothing and the next one is still told the amount`() {
        val broken = FakeSettings(broken = true)
        phrases.showOn(broken)
        phrases.progress(5, 18)
        phrases.checking()
        phrases.stopped()
        phrases.progress(9, 18)
        phrases.showOn(broken)
        assertEquals("app: every call was made", listOf("row", "5 of 18", "checking", "stopped", "9 of 18", "row", "9 of 18"), broken.told)
        val view = FakeSettings()
        phrases.showOn(view)
        assertEquals("app: the amount was kept", listOf("row", "9 of 18"), view.told)
    }

    @Test
    fun `a pressed download moves the bar of the open settings view from its begin to its end`() {
        val view = FakeSettings()
        phrases.showOn(view)
        phrases.download()
        assertEquals("app: the bar is there at the press", listOf("row", "0 of 0"), view.told)
        background.runAll()
        main.runAll()
        val expected = listOf("row", "0 of 0", "refresh", "5 of 18", "checking", "stopped", "refresh")
        assertEquals("app: begin, amount, check and end, with a redraw at the begin and at the end", expected, view.told)
    }

    @Test
    fun `a download that began by itself with no view shows its amount in the view made later`() {
        val view = FakeSettings()
        midway = {
            main.runAll()
            phrases.showOn(view)
        }
        phrases.onAppOpened()
        background.runAll()
        assertEquals("app: the amount already done", listOf("row", "5 of 18"), view.told)
        main.runAll()
        assertEquals("app: it goes on from there", listOf("row", "5 of 18", "checking", "stopped", "refresh"), view.told)
    }

    @Test
    fun `the settings view is held through a weak reference for the bar`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/PhraseState.kt")).code
        assertEquals("app: the view must be wrapped once", 1, code.split("shown = WeakReference(control)").size - 1)
        assertEquals("app: the field must hold the weak reference", 1, code.split("var shown: WeakReference<DownloadControl>?").size - 1)
    }
}
