package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.ModelMessages
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceReason
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A download asks for its source before anything is named, asked or installed. Upstream can upload a file again under
 * the same name, so the address and the checksum in the registry may name a file that is gone. The queues are run by
 * hand, so the order is exact, and the source is a script: no test here makes a request.
 */
internal class ModelResolveFirstTest {

    /** Writes every call down, the search included. */
    private class Shown : ModelDownloadNotice {
        val log: MutableList<String> = ArrayList()
        override fun looking() { log.add("looking") }
        override fun downloading(sentence: String) { log.add("downloading:$sentence") }
        override fun done() { log.add("done") }
        override fun failed(sentence: String) { log.add("failed:$sentence") }
    }

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val shown = Shown()
    private val outcomes: MutableList<DownloadOutcome> = ArrayList()
    private val asked: MutableList<ModelEntry> = ArrayList()
    private var installer = ModelFakeInstaller(InstallOutcome.Installed)
    private var metered: () -> Boolean = { false }

    /** The file upstream serves in place of the one the registry pins. */
    private val github = ResolvedPin("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/935169431", "daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8", 488_343_609L, PinSource.GITHUB)
    private val server = ResolvedPin("https://box.example/v1/models/files/ab", "ab".repeat(32), 498_000_001L, PinSource.SERVER)
    private var answer: () -> SourceResult = { SourceResult.Resolved(github, fellBack = false) }

    private val sources = ModelSources({ "" }, { _ -> { entry -> asked.add(entry); answer() } })

    private fun downloader(asks: Boolean = true): ModelDownloader = ModelDownloader(
        installer = installer,
        selectedId = { "parakeet" },
        background = background,
        main = main,
        notice = shown,
        metered = { metered() },
        askOnMetered = asks,
        sources = sources,
    )

    private fun runQueues() {
        while (background.queued + main.queued > 0) {
            background.runAll()
            main.runAll()
        }
    }

    @Test
    fun `the installer gets the file the source names, not the one in the registry`() {
        downloader().requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        val installed = installer.entries.single()
        assertEquals("app: the address of the download", github.url, installed.url)
        assertEquals("app: the checksum of the download", github.sha256, installed.sha256)
        assertEquals("app: the size of the download", github.sizeBytes, installed.sizeBytes)
        assertNotEquals("control: the registry names another file", ModelRegistry.PARAKEET.url, github.url)
        assertEquals("app: every other field is the registry's", ModelRegistry.PARAKEET, installed.copy(url = ModelRegistry.PARAKEET.url, sha256 = ModelRegistry.PARAKEET.sha256, sizeBytes = ModelRegistry.PARAKEET.sizeBytes, sizeMb = ModelRegistry.PARAKEET.sizeMb))
        assertEquals("app: the download ends", listOf<DownloadOutcome>(DownloadOutcome.Done("parakeet")), outcomes)
    }

    @Test
    fun `nothing is named while the source is asked, and then the source and its size are`() {
        answer = { SourceResult.Resolved(server, fellBack = false) }
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        assertEquals("app: only the search is shown", listOf("looking"), shown.log)
        assertEquals("app: the source is not asked on the main thread", 0, asked.size)
        assertEquals("app: the model counts as downloading, so it is not deleted now", "parakeet", d.downloadingId())
        d.requestDownload("small") { outcomes.add(it) }
        assertEquals("app: a second request waits for no search", listOf<DownloadOutcome>(DownloadOutcome.AlreadyRunning), outcomes)
        runQueues()
        assertEquals(
            "app: search, source, end",
            listOf("looking", "downloading:Downloading the speech model from your Breaker server (499 MB)...", "done"),
            shown.log,
        )
        assertEquals("app: the source is asked once, about the registry's entry", listOf(ModelRegistry.PARAKEET), asked)
    }

    @Test
    fun `a source that cannot give the model ends the download with its own sentence`() {
        answer = { SourceResult.Refused(SourceReason.GITHUB_BUSY, 12) }
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        val sentence = "GitHub is busy. Try again in 12 minutes."
        assertEquals("app: the sentence is shown", listOf("looking", "failed:$sentence"), shown.log)
        assertEquals("app: the answer says that it was the source", listOf<DownloadOutcome>(DownloadOutcome.Failed(sentence, fromSource = true)), outcomes)
        assertEquals("app: nothing was installed", 0, installer.entries.size)
        assertNull("app: no download is left running", d.downloadingId())
        answer = { SourceResult.Resolved(github, fellBack = false) }
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: the next tap asks again and downloads", DownloadOutcome.Done("parakeet"), outcomes.last())
    }

    @Test
    fun `a source that is busy during the download shows its own sentence, every other refusal the old one`() {
        val busy = "Your server is busy. Try again in 3 minutes."
        installer = ModelFakeInstaller(
            InstallOutcome.Refused(busy, ModelInstaller.Refusal.SOURCE_BUSY),
            InstallOutcome.Refused("The model could not be downloaded.", ModelInstaller.Refusal.FETCH_FAILED),
        )
        val d = downloader()
        repeat(2) { d.requestDownload("parakeet") { outcomes.add(it) }; runQueues() }
        assertEquals("app: the two answers", listOf(DownloadOutcome.Failed(busy, fromSource = true), DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED)), outcomes)
        assertEquals("app: the last line of each", listOf("failed:$busy", "failed:${ModelSentences.DOWNLOAD_FAILED}"), shown.log.filter { it.startsWith("failed:") })
    }

    @Test
    fun `on mobile data the ask names the size of the file the source has`() {
        metered = { true }
        answer = { SourceResult.Resolved(server, fellBack = false) }
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: search, then the ask", listOf("looking", "failed:You are on mobile data. Tap Download again to use 499 MB."), shown.log)
        assertEquals("app: the size in mebibytes, rounded up, and the megabytes of the ask", listOf<DownloadOutcome>(DownloadOutcome.NeedsConfirm("parakeet", 475, 499)), outcomes)
        assertEquals("app: nothing was installed", 0, installer.entries.size)
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: the second tap is the yes", DownloadOutcome.Done("parakeet"), outcomes.last())
        assertEquals("app: from the server", server.url, installer.entries.single().url)
    }

    @Test
    fun `a downloader that never asks makes no request on mobile data, also when the network changes at that moment`() {
        val readings = mutableListOf(true, false, false)
        metered = { readings.removeAt(0) }
        downloader(asks = false).requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: the source is not asked", 0, asked.size)
        assertEquals("app: nothing is shown", emptyList<String>(), shown.log)
        assertEquals("app: the registry's own file is not fetched either", 0, installer.entries.size)
        assertEquals("app: one reading decides", 2, readings.size)
    }

    @Test
    fun `a downloader that never asks stops when mobile data began during the search, and ends the search`() {
        val readings = mutableListOf(false, true)
        metered = { readings.removeAt(0) }
        val d = downloader(asks = false)
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: nothing was installed", 0, installer.entries.size)
        assertEquals("app: the search began and ended", listOf("looking", "failed"), shown.log.map { it.substringBefore(":") })
        assertNull("app: no download is left running", d.downloadingId())
    }

    @Test
    fun `a pressed download goes ahead on mobile data without an ask`() {
        metered = { true }
        downloader(asks = false).requestDownload("parakeet", allowMetered = true) { outcomes.add(it) }
        runQueues()
        assertEquals("app: the pressed download is done", listOf<DownloadOutcome>(DownloadOutcome.Done("parakeet")), outcomes)
        assertEquals("app: the source was asked", 1, asked.size)
    }

    @Test
    fun `a search that breaks ends as a failed download and leaves the next one free`() {
        val d = downloader()
        answer = { throw IllegalStateException("source broke") }
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        background.refuse = true
        d.requestDownload("parakeet") { outcomes.add(it) }
        background.refuse = false
        assertEquals("app: both end with the plain sentence", List(2) { DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED) }, outcomes)
        assertEquals("app: each search has an end", List(2) { listOf("looking", "failed:${ModelSentences.DOWNLOAD_FAILED}") }.flatten(), shown.log)
        d.requestDownload("parakeet") { outcomes.add(it) }
        main.refuse = true
        background.runAll()
        main.refuse = false
        assertNull("app: an answer that cannot be posted leaves no download running", d.downloadingId())
        answer = { SourceResult.Resolved(github, fellBack = false) }
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: the next one downloads", DownloadOutcome.Done("parakeet"), outcomes.last())
    }

    /** The source line of the model in use at three moments of one request: while the source is asked, while it downloads, after it. */
    private fun linesOf(d: ModelDownloader): List<String?> {
        d.requestDownload("parakeet") { outcomes.add(it) }
        val asking = sources.lineFor("parakeet")
        background.runAll()
        main.runAll()
        val running = sources.lineFor("parakeet")
        runQueues()
        return listOf(asking, running, sources.lineFor("parakeet"))
    }

    @Test
    fun `the source line of a model is there from the start of its download, and an installed model keeps it`() {
        val d = downloader()
        assertEquals("app: no source is named before one is found", listOf(null, ModelMessages.FROM_GITHUB, ModelMessages.FROM_GITHUB), linesOf(d))
        assertNull("app: another model has none", sources.lineFor("small"))
        answer = { SourceResult.Resolved(github, fellBack = true) }
        assertEquals("app: a later download replaces it", listOf(null, ModelMessages.FELL_BACK_TO_GITHUB, ModelMessages.FELL_BACK_TO_GITHUB), linesOf(d))
    }

    @Test
    fun `a second try names no source while the source is asked`() {
        installer = ModelFakeInstaller(InstallOutcome.Refused("x", ModelInstaller.Refusal.FETCH_FAILED), InstallOutcome.Installed)
        val d = downloader()
        assertEquals("app: a failed first try leaves no line, there is no copy", listOf(null, ModelMessages.FROM_GITHUB, null), linesOf(d))
        answer = { SourceResult.Resolved(server, fellBack = false) }
        assertEquals("app: the second try", listOf(null, ModelMessages.FROM_SERVER, ModelMessages.FROM_SERVER), linesOf(d))
    }

    @Test
    fun `an update that does not end with a new copy gives the old line back`() {
        installer = ModelFakeInstaller(InstallOutcome.Installed, InstallOutcome.Refused("x", ModelInstaller.Refusal.FETCH_FAILED))
        answer = { SourceResult.Resolved(server, fellBack = false) }
        val d = downloader()
        linesOf(d)
        answer = { SourceResult.Resolved(github, fellBack = true) }
        assertEquals("app: a failed download", listOf(null, ModelMessages.FELL_BACK_TO_GITHUB, ModelMessages.FROM_SERVER), linesOf(d))
        metered = { true }
        assertEquals("app: the ask on mobile data", listOf(null, ModelMessages.FROM_SERVER, ModelMessages.FROM_SERVER), linesOf(d))
        metered = { false }
        answer = { SourceResult.Refused(SourceReason.GITHUB_UNREACHABLE) }
        assertEquals("app: a source that has nothing", listOf(null, ModelMessages.FROM_SERVER, ModelMessages.FROM_SERVER), linesOf(d))
        d.requestDownload("parakeet") { outcomes.add(it) }
        main.refuse = true
        background.runAll()
        main.refuse = false
        assertEquals("app: an answer that cannot be posted", ModelMessages.FROM_SERVER, sources.lineFor("parakeet"))
    }

    @Test
    fun `a request for one model leaves the line of another alone`() {
        val d = downloader()
        linesOf(d)
        answer = { SourceResult.Resolved(server, fellBack = false) }
        d.requestDownload("small") { outcomes.add(it) }
        assertEquals("app: while the other source is asked", listOf(null, ModelMessages.FROM_GITHUB), listOf(sources.lineFor("small"), sources.lineFor("parakeet")))
        runQueues()
        assertEquals("app: each has its own", listOf(ModelMessages.FROM_SERVER, ModelMessages.FROM_GITHUB), listOf(sources.lineFor("small"), sources.lineFor("parakeet")))
    }

    @Test
    fun `a new copy whose end cannot be posted keeps its line`() {
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        background.runAll()
        main.runAll()
        main.refuse = true
        background.runAll()
        main.refuse = false
        assertEquals("app: the copy on the phone is the new one", ModelMessages.FROM_GITHUB, sources.lineFor("parakeet"))
    }
}
