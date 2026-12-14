package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the default of the mobile-data reading: a downloader built without a reading counts the
 * network as metered, so a caller that forgets to pass one asks first instead of downloading at once.
 */
internal class ModelMeteredDefaultTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val notice = ModelRecordingNotice()
    private val installer = ModelFakeInstaller(InstallOutcome.Installed)
    private val outcomes: MutableList<DownloadOutcome> = ArrayList()

    @Test
    fun `a downloader built without a metered reading asks before a download`() {
        val downloader = ModelDownloader(
            installer = installer,
            selectedId = { "small" },
            lookup = { id -> modelEntryFor(id) },
            background = background,
            main = main,
            notice = notice,
        )
        downloader.requestDownload("parakeet") { outcomes.add(it) }
        assertEquals(
            "app: with no reading the request asks first",
            listOf<DownloadOutcome>(DownloadOutcome.NeedsConfirm("parakeet", 1)),
            outcomes,
        )
        assertEquals("app: nothing is handed to the background without a reading", 0, background.submitted)
        background.runAll()
        main.runAll()
        assertEquals("app: nothing was installed without a reading", 0, installer.entries.size)
    }
}
