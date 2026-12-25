package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The byte reports of the keyword download reach its bar: the real downloader over a scripted install, with queues
 * run by hand. The log holds what the bar was told and each redraw the notice asked for, in order.
 */
internal class KeywordBarNoticeTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val log: MutableList<String> = ArrayList()
    private val answers: MutableList<DownloadOutcome> = ArrayList()
    private val archive: Long = ModelRegistry.KWS_GIGASPEECH_3M.sizeBytes

    /** A bar that writes each call into [log], and then throws while [broken] is set. */
    private inner class RecordingBar(private val broken: Boolean = false) : KeywordBar {
        override fun progress(doneMb: Int, totalMb: Int) = told("progress $doneMb of $totalMb")
        override fun checking() = told("checking")
        override fun stopped() = told("stopped")

        private fun told(call: String) {
            log.add(call)
            if (broken) throw IllegalStateException("bar broke")
        }
    }

    /** An install that sends the scripted (received, total) pairs and answers [outcome]. */
    private class ScriptedInstall(
        private val reports: List<Pair<Long, Long>>,
        private val outcome: InstallOutcome = InstallOutcome.Installed,
    ) : ModelInstallPort {
        override fun install(entry: ModelEntry): InstallOutcome = outcome

        override fun install(entry: ModelEntry, onProgress: (received: Long, total: Long) -> Unit): InstallOutcome {
            for ((received, total) in reports) onProgress(received, total)
            return outcome
        }
    }

    private fun downloaderOver(
        port: ModelInstallPort,
        bar: KeywordBar = RecordingBar(),
        metered: Boolean = false,
        onChange: () -> Unit = { log.add("redraw") },
    ): ModelDownloader = keywordDownloaderOver(port, background, main, { metered }, QuietDownloadNotice(bar, onChange))

    /** Runs one whole download. */
    private fun ModelDownloader.runWhole(allowMetered: Boolean = false) {
        requestDownload(KEYWORD_MODEL_ID, allowMetered) { answers.add(it) }
        background.runAll()
        main.runAll()
    }

    private val done: List<DownloadOutcome> = listOf(DownloadOutcome.Done(KEYWORD_MODEL_ID))

    @Test
    fun `the begin of a download puts the bar at nothing done before any byte is in`() {
        downloaderOver(ScriptedInstall(emptyList())).requestDownload(KEYWORD_MODEL_ID) {}
        assertEquals("app: the bar starts at once, with no known total", listOf("redraw", "progress 0 of 0"), log)
    }

    @Test
    fun `a byte report moves the bar to the megabytes done and the total`() {
        downloaderOver(ScriptedInstall(listOf(5_000_000L to archive))).runWhole()
        assertEquals("app: 5,000,000 of $archive bytes is 5 of 18", listOf("redraw", "progress 0 of 0", "progress 5 of 18", "redraw", "stopped"), log)
    }

    @Test
    fun `a report with no known total moves the bar with a total of 0`() {
        downloaderOver(ScriptedInstall(listOf(5_000_000L to -1L))).runWhole()
        assertEquals("app: the total stays unknown", listOf("redraw", "progress 0 of 0", "progress 5 of 0", "redraw", "stopped"), log)
    }

    @Test
    fun `once every byte is in the bar shows the check`() {
        downloaderOver(ScriptedInstall(listOf(archive to archive))).runWhole()
        assertEquals("app: all bytes are the check, not an amount", listOf("redraw", "progress 0 of 0", "checking", "redraw", "stopped"), log)
    }

    @Test
    fun `a download that fails stops the bar too`() {
        val refused = InstallOutcome.Refused("no", ModelInstaller.Refusal.FETCH_FAILED)
        downloaderOver(ScriptedInstall(listOf(5_000_000L to archive), refused)).runWhole()
        assertEquals("app: the end of a failed download", listOf("progress 5 of 18", "redraw", "stopped"), log.takeLast(3))
        assertEquals("app: it did fail", listOf<DownloadOutcome>(DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED)), answers)
    }

    @Test
    fun `a pressed download on mobile data moves the bar like a quiet one`() {
        val port = KeywordInstallPort(
            stopping = ScriptedInstall(listOf(1_000_000L to archive)),
            allowed = ScriptedInstall(listOf(5_000_000L to archive)),
        )
        downloaderOver(port, metered = true).runWhole(allowMetered = true)
        assertEquals("app: the reports of the pressed fetch", listOf("progress 0 of 0", "progress 5 of 18", "stopped"), log.filter { it != "redraw" })
        log.clear()
        downloaderOver(port).runWhole()
        assertEquals("app: the reports of the quiet fetch", listOf("progress 0 of 0", "progress 1 of 18", "stopped"), log.filter { it != "redraw" })
    }

    @Test
    fun `a request that is refused on mobile data leaves the bar alone`() {
        downloaderOver(ScriptedInstall(listOf(5_000_000L to archive)), metered = true).runWhole()
        assertEquals("app: nothing began, so nothing is told", emptyList<String>(), log)
    }

    @Test
    fun `a bar that throws stops neither the redraws nor the download`() {
        downloaderOver(ScriptedInstall(listOf(5_000_000L to archive)), RecordingBar(broken = true)).runWhole()
        assertEquals("app: every call was made", listOf("redraw", "progress 0 of 0", "progress 5 of 18", "redraw", "stopped"), log)
        assertEquals("app: the download went on to its end", done, answers)
    }

    @Test
    fun `a redraw that throws keeps no report from the bar`() {
        downloaderOver(ScriptedInstall(listOf(5_000_000L to archive)), onChange = { throw IllegalStateException("redraw broke") }).runWhole()
        assertEquals("app: the bar was told everything", listOf("progress 0 of 0", "progress 5 of 18", "stopped"), log)
        assertEquals("app: the download went on to its end", done, answers)
    }

    @Test
    fun `the downloader the app builds hands its bar to the notice`() {
        val store = LocalModelStore(File("no-such-folder"))
        keywordDownloaderFor(store, ModelSources({ "" }), background, main, RecordingBar(), { false }) { log.add("redraw") }.requestDownload(KEYWORD_MODEL_ID) {}
        assertEquals("app: the begin reached both; the install itself was never run", listOf("redraw", "progress 0 of 0"), log)
    }

    @Test
    fun `a late bar is asked for at each call and not before`() {
        var asked = 0
        val late = KeywordBar.late { asked += 1; RecordingBar() }
        assertEquals("app: making it asks for nothing, because the bar may not exist yet", 0, asked)
        late.progress(5, 18)
        late.checking()
        late.stopped()
        assertEquals("app: each call is passed on", listOf("progress 5 of 18", "checking", "stopped"), log)
        assertEquals("app: asked once a call", 3, asked)
    }
}
