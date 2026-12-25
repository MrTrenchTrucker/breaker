package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.ModelMessages
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceReason
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.dictation.ui.DownloadControl
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a screen reads at the very moment it is told something. It draws inside that call, so the source line and the
 * running download have to be right by then and not just after it. Also what a settings view made during a download gets.
 */
internal class DownloadAtEachCallTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val outcomes: MutableList<DownloadOutcome> = ArrayList()
    private var metered = false
    private var answer: SourceResult = found(PinSource.SERVER)
    private var installs: InstallOutcome = InstallOutcome.Installed
    private val sources = ModelSources({ "" }, { _ -> { answer } })

    /** One line for each call: its name, then all that a screen reads in it. A new thing to read is one more word here. */
    private inner class Reading : ModelDownloadNotice {
        val read: MutableList<String> = ArrayList()
        override fun looking() = note("looking")
        override fun downloading(sentence: String) = note("downloading")
        override fun done() = note("done")
        override fun failed(sentence: String) = note("failed")
        private fun note(call: String) {
            read.add("$call: line ${sources.lineFor("parakeet")}, running ${downloader.downloadingId()}")
        }
    }

    private val reading = Reading()
    private val downloader: ModelDownloader = ModelDownloader(
        installer = object : ModelInstallPort {
            override fun install(entry: dev.breaker.shared.models.ModelEntry): InstallOutcome = installs
        },
        selectedId = { "parakeet" },
        background = background,
        main = main,
        notice = reading,
        metered = { metered },
        sources = sources,
    )

    private fun found(source: PinSource) = SourceResult.Resolved(ResolvedPin("https://box.example/file", "ab".repeat(32), 498_000_001L, source), fellBack = false)

    /** One whole request; answers what a screen read during it. */
    private fun request(): List<String> {
        reading.read.clear()
        downloader.requestDownload("parakeet") { outcomes.add(it) }
        while (background.queued + main.queued > 0) {
            background.runAll()
            main.runAll()
        }
        return reading.read.toList()
    }

    @Test
    fun `the source line and the running download are right inside each call`() {
        val server = ModelMessages.FROM_SERVER
        val github = ModelMessages.FROM_GITHUB
        assertEquals("app: a first download", listOf("looking: line null, running parakeet", "downloading: line $server, running parakeet", "done: line $server, running null"), request())
        answer = found(PinSource.GITHUB)
        installs = InstallOutcome.Refused("x", ModelInstaller.Refusal.FETCH_FAILED)
        assertEquals("app: an update that fails", listOf("looking: line null, running parakeet", "downloading: line $github, running parakeet", "failed: line $server, running null"), request())
        answer = SourceResult.Refused(SourceReason.GITHUB_UNREACHABLE)
        assertEquals("app: a source that has nothing", listOf("looking: line null, running parakeet", "failed: line $server, running null"), request())
        answer = found(PinSource.GITHUB)
        metered = true
        assertEquals("app: the ask on mobile data", listOf("looking: line null, running parakeet", "failed: line $server, running null"), request())
    }

    @Test
    fun `a yes for mobile data is gone after a download over another network`() {
        metered = true
        request()
        metered = false
        request()
        metered = true
        request()
        val ask = DownloadOutcome.NeedsConfirm("parakeet", 475, 499)
        assertEquals("app: asked, loaded without a question, asked again", listOf(ask, DownloadOutcome.Done("parakeet"), ask), outcomes)
    }

    /** A settings view: what its bar was told. */
    private class Bar(private val broken: Boolean = false) : DownloadControl {
        val told: MutableList<String> = ArrayList()
        override fun refresh() {}
        override fun focusDownload(): Boolean = false
        override fun downloadProgress(doneMb: Int, totalMb: Int) = tell("$doneMb of $totalMb")
        override fun downloadChecking() = tell("checking")
        override fun downloadStopped() = tell("stopped")
        private fun tell(call: String) {
            told.add(call)
            if (broken) throw IllegalStateException("view broke")
        }
    }

    @Test
    fun `a settings view made during a download gets its bar`() {
        val forwarder = ForwardingDownloadNotice(ModelRecordingNotice())
        val screen = ModelRecordingNotice()
        forwarder.setListener(screen)
        fun made(): List<String> = Bar().also { forwarder.showOn(it) }.told
        assertEquals("app: no download", emptyList<String>(), made())
        forwarder.looking()
        assertEquals("app: while the source is asked", listOf("0 of 0"), made())
        forwarder.downloading("from GitHub")
        assertEquals("app: at the start", listOf("0 of 0"), made())
        forwarder.progress("120 of 366", 120, 366)
        assertEquals("app: the last amount", listOf("120 of 366"), made())
        forwarder.progress(ModelSentences.CHECKING, 0, 0)
        assertEquals("app: while the file is checked", listOf("checking"), made())
        val broken = Bar(broken = true)
        forwarder.showOn(broken)
        forwarder.showOn("no view of a download")
        assertEquals("app: a view that throws was told and stopped nothing", listOf("checking"), broken.told)
        forwarder.done()
        assertEquals("app: after the end", emptyList<String>(), made())
        assertEquals("app: the open screen is told nothing twice", listOf("downloading:from GitHub", "done"), screen.log)
    }

    @Test
    fun `an end that no screen heard waits for the next screen, not for a new view`() {
        val forwarder = ForwardingDownloadNotice(ModelRecordingNotice())
        forwarder.looking()
        forwarder.failed("missed")
        val view = Bar()
        forwarder.showOn(view)
        assertEquals("app: the view is told no old end", emptyList<String>(), view.told)
        val screen = ModelRecordingNotice()
        forwarder.setListener(screen)
        assertEquals("app: the screen still hears it", listOf("failed:missed"), screen.log)
    }
}
