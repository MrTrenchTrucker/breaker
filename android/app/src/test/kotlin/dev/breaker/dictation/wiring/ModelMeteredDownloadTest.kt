package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the mobile-data rule of the model download (issue #718): on a metered network a request starts
 * nothing and asks first, with the size; the same model asked for again (a second tap) goes ahead; a
 * caller that passes allowMetered goes ahead at once; a reader that throws counts as metered. On an
 * unmetered network nothing changes. The queues are run by hand, so the order is exact.
 */
internal class ModelMeteredDownloadTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val notice = ModelRecordingNotice()
    private val installer = ModelFakeInstaller(InstallOutcome.Installed)
    private val outcomes: MutableList<DownloadOutcome> = ArrayList()
    private var meteredNow: Boolean = true
    private var meteredThrows: Boolean = false

    private fun downloader(): ModelDownloader = ModelDownloader(
        installer = installer,
        selectedId = { "small" },
        lookup = { id -> modelEntryFor(id) },
        background = background,
        main = main,
        notice = notice,
        metered = { if (meteredThrows) throw IllegalStateException("no reading") else meteredNow },
    )

    private fun runQueues() {
        background.runAll()
        main.runAll()
    }

    private val askSentence: String = ModelSentences.meteredFor(1)

    @Test
    fun `on a metered network the first request starts nothing and asks with the size`() {
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        assertEquals("app: the request answers at once with the ask", listOf<DownloadOutcome>(DownloadOutcome.NeedsConfirm("parakeet", 1)), outcomes)
        assertEquals("app: nothing is handed to the background on mobile data", 0, background.submitted)
        assertNull("app: no download is running after the ask", d.downloadingId())
        assertEquals("app: the ask is shown through the notice, with the size", listOf("failed:$askSentence"), notice.log)
        runQueues()
        assertEquals("app: nothing was installed", 0, installer.entries.size)
    }

    @Test
    fun `asking again for the same model on a metered network goes ahead`() {
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: the second tap installs the model", listOf("parakeet"), installer.entries.map { it.id })
        assertEquals("app: ask, then done", listOf(DownloadOutcome.NeedsConfirm("parakeet", 1), DownloadOutcome.Done("parakeet")), outcomes)
    }

    @Test
    fun `asking for another model does not use the first model's yes`() {
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        d.requestDownload("small") { outcomes.add(it) }
        runQueues()
        assertEquals("app: the other model is asked for too", listOf(DownloadOutcome.NeedsConfirm("parakeet", 1), DownloadOutcome.NeedsConfirm("small", 1)), outcomes)
        assertEquals("app: nothing was installed", 0, installer.entries.size)
    }

    @Test
    fun `the yes is spent once the download starts`() {
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        d.requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        d.requestDownload("parakeet") { outcomes.add(it) }
        assertEquals("app: a later request asks again", DownloadOutcome.NeedsConfirm("parakeet", 1), outcomes.last())
        assertEquals("app: one install only", 1, installer.entries.size)
    }

    @Test
    fun `allowMetered goes ahead at once on a metered network`() {
        downloader().requestDownload("parakeet", allowMetered = true) { outcomes.add(it) }
        runQueues()
        assertEquals("app: installed without an ask", listOf<DownloadOutcome>(DownloadOutcome.Done("parakeet")), outcomes)
    }

    @Test
    fun `a metered reader that throws counts as metered`() {
        meteredThrows = true
        downloader().requestDownload("parakeet") { outcomes.add(it) }
        assertEquals("app: a broken reading asks first", listOf<DownloadOutcome>(DownloadOutcome.NeedsConfirm("parakeet", 1)), outcomes)
        assertEquals("app: nothing started", 0, background.submitted)
    }

    @Test
    fun `on an unmetered network the first request starts as before`() {
        meteredNow = false
        downloader().requestDownload("parakeet") { outcomes.add(it) }
        runQueues()
        assertEquals("app: installed without an ask", listOf<DownloadOutcome>(DownloadOutcome.Done("parakeet")), outcomes)
        assertTrue("app: no ask sentence was shown", notice.log.none { it == "failed:$askSentence" })
    }

    @Test
    fun `a request while one runs is still refused as already running, not asked`() {
        meteredNow = false
        val d = downloader()
        d.requestDownload("parakeet") { outcomes.add(it) }
        meteredNow = true
        d.requestDownload("small") { outcomes.add(it) }
        assertEquals("app: the second request answers already running", DownloadOutcome.AlreadyRunning, outcomes.last())
    }

    @Test
    fun `the selected-model request asks too`() {
        downloader().requestDownload { outcomes.add(it) }
        assertEquals("app: the no-id request asks for the selected model", listOf<DownloadOutcome>(DownloadOutcome.NeedsConfirm("small", 1)), outcomes)
    }

    @Test
    fun `the ask sentence is short plain ASCII and names the size in MB`() {
        val sentence = ModelSentences.meteredFor(349)
        assertEquals("app: the ask sentence", "You are on mobile data. Tap Download again to use 366 MB.", sentence)
        assertTrue("app: over 63 characters", sentence.length <= 63)
        assertTrue("app: not ASCII", sentence.all { it.code in 32..126 })
    }
}
