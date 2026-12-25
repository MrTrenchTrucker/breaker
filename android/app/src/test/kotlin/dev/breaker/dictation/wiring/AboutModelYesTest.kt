package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.dictation.ui.AboutControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The yes for mobile data in About. "Update model" asks first, and the ask stands only on the row that was pressed: an
 * About screen that is opened anew has new rows without it. So a press there has to ask again, whenever the ask came.
 */
internal class AboutModelYesTest {
    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val installer = ModelFakeInstaller(InstallOutcome.Installed)
    private val copy = ResolvedPin("https://box.example/file", "ab".repeat(32), 488_000_001L, PinSource.SERVER)
    private val sources = ModelSources({ "" }, { _ -> { SourceResult.Resolved(copy, fellBack = false) } })
    private val downloader = ModelDownloader(
        installer = installer,
        selectedId = { "parakeet" },
        background = background,
        main = main,
        notice = ModelRecordingNotice(),
        metered = { true },
        sources = sources,
    )

    /** One About screen, opened anew: its rows, the press on Update model, and the line it shows. */
    private inner class About : AboutControl {
        var line: String? = null
        private var press: () -> Unit = {}
        val rows = AboutModelRows(
            control = this,
            main = main,
            installed = { listOf(modelEntryFor("parakeet") to "old") },
            newer = { _, _ -> copy },
            update = { id, onFinished -> downloader.requestDownload(id, onFinished) },
            forget = sources::forget,
        ).also { it.attach() }

        override fun bind(onCheck: () -> Unit, onInstall: () -> Unit) {}
        override fun show(admin: Boolean, updateAvailable: Boolean, installReady: Boolean, checking: Boolean, installing: Boolean, failed: Boolean, upToDate: Boolean) {}
        override fun refresh() {}
        override fun bindModelUpdates(onSpeech: () -> Unit, onPhrases: () -> Unit) { press = onSpeech }
        override fun showModelUpdates(speechMb: Int?, speechLine: String?, phrasesMb: Int?, phrasesLine: String?, busy: Boolean) { line = speechLine }

        fun offered(): About = apply { rows.ask(); main.runAll() }
        fun pressed(): About = apply { press() }
    }

    private fun runQueues() {
        while (background.queued + main.queued > 0) {
            background.runAll()
            main.runAll()
        }
    }

    private val ask = "You are on mobile data. Tap Update model again to use 489 MB."

    private fun assertAsks(what: String, about: About) {
        assertEquals("app: $what: the new screen shows no ask", null, about.line)
        about.pressed()
        runQueues()
        assertEquals("app: $what: the press asks", ask, about.line)
        assertEquals("app: $what: nothing was loaded over mobile data", 0, installer.entries.size)
    }

    @Test
    fun `the second press on the row that shows the ask loads the update`() {
        val about = About().offered().pressed()
        runQueues()
        assertEquals("app: the ask", ask, about.line)
        about.pressed()
        runQueues()
        assertEquals("app: the yes was taken", 1, installer.entries.size)
    }

    @Test
    fun `an About screen that is opened anew asks again, whenever the ask came`() {
        val first = About().offered().pressed()
        runQueues()
        assertEquals("app: the ask", ask, first.line)
        first.rows.release()
        assertAsks("closed after the ask", About().offered())

        val second = About().offered().pressed()
        second.rows.release()
        runQueues()
        assertAsks("closed while the source was asked, opened after the ask", About().offered())

        val third = About().offered().pressed()
        third.rows.release()
        val open = About().offered()
        runQueues()
        assertAsks("closed while the source was asked, open again before the ask", open)

        val turned = About().offered().pressed()
        runQueues()
        assertEquals("app: the ask before the phone is turned, which closes no About", ask, turned.line)
        assertAsks("the phone was turned", About().offered())
    }

    @Test
    fun `a row that another check found anew asks again`() {
        val about = About().offered().pressed()
        runQueues()
        assertEquals("app: the ask", ask, about.line)
        assertAsks("another check", about.offered())
    }

    @Test
    fun `the app gives About the call that takes the old ask away`() {
        val wired = Regex("\\bforget\\s*=\\s*app\\s*\\.\\s*tileHost\\s*\\.\\s*modelSources\\s*::\\s*forget\\b")
        val text = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/InfoScreensWiring.kt")
        assertEquals("app: the real file", 1, wired.findAll(AppSourceFiles.strip(text).code).count())
        val line = "forget = app.tileHost.modelSources::forget,"
        assertTrue("app: the text to change is there", line in text)
        assertEquals("app: without the line", 0, wired.findAll(AppSourceFiles.strip(text.replace(line, "")).code).count())
    }
}
