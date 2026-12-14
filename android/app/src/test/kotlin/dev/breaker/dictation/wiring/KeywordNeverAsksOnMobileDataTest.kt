package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keyword model is never fetched on mobile data without a tap, also when the phone's network answer changes
 * between the two readings of one request (the start reads it, then the downloader reads it again). The keyword
 * downloader never remembers a refusal as a yes; the speech downloader still does (the ask, then the yes).
 */
internal class KeywordNeverAsksOnMobileDataTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val installer = ModelFakeInstaller(InstallOutcome.Installed)

    /** Answers the scripted readings in order, then the last one for ever. */
    private class Readings(private vararg val answers: Boolean) {
        var reads: Int = 0
            private set

        fun next(): Boolean {
            val answer = answers[minOf(reads, answers.size - 1)]
            reads += 1
            return answer
        }
    }

    @Test
    fun `two flips between the readings never start a fetch on mobile data`() {
        val readings = Readings(false, true, false, true)
        val downloader = keywordDownloaderFor(installer, background, main) { readings.next() }
        val auto = KeywordAutoDownload(
            installed = { false },
            metered = { readings.next() },
            request = { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, onFinished) },
        )
        auto.maybeStart()
        auto.maybeStart()
        background.runAll()
        main.runAll()
        assertEquals("app: four readings were taken, two per trigger", 4, readings.reads)
        assertEquals("app: nothing was handed to the background", 0, background.submitted)
        assertEquals("app: the keyword model was not fetched on mobile data", 0, installer.entries.size)
    }

    @Test
    fun `a second request on mobile data is refused like the first and is never a yes`() {
        val downloader = keywordDownloaderFor(installer, background, main) { true }
        val answers = ArrayList<DownloadOutcome>()
        downloader.requestDownload(KEYWORD_MODEL_ID) { answers.add(it) }
        downloader.requestDownload(KEYWORD_MODEL_ID) { answers.add(it) }
        downloader.requestDownload(KEYWORD_MODEL_ID) { answers.add(it) }
        background.runAll()
        main.runAll()
        assertEquals("app: three answers", 3, answers.size)
        assertTrue("app: every request on mobile data is refused, got $answers", answers.all { it is DownloadOutcome.NeedsConfirm })
        assertEquals("app: nothing installed on mobile data", 0, installer.entries.size)
    }

    @Test
    fun `a refusal on mobile data leaves no yes behind for an unmetered request`() {
        var metered = true
        val downloader = keywordDownloaderFor(installer, background, main) { metered }
        downloader.requestDownload(KEYWORD_MODEL_ID) {}
        metered = false
        downloader.requestDownload(KEYWORD_MODEL_ID) {}
        background.runAll()
        main.runAll()
        assertEquals("app: the unmetered request goes ahead by itself", 1, installer.entries.size)
        metered = true
        downloader.requestDownload(KEYWORD_MODEL_ID) {}
        background.runAll()
        main.runAll()
        assertEquals("app: the next mobile data request starts nothing", 1, installer.entries.size)
    }

    @Test
    fun `the speech downloader still asks first and goes ahead on the second request`() {
        val speech = ModelFakeInstaller(InstallOutcome.Installed)
        val downloader = ModelDownloader(
            installer = speech,
            selectedId = { "small" },
            lookup = { modelEntryFor(it) },
            background = background,
            main = main,
            notice = ModelRecordingNotice(),
            metered = { true },
        )
        val answers = ArrayList<DownloadOutcome>()
        downloader.requestDownload("small") { answers.add(it) }
        downloader.requestDownload("small") { answers.add(it) }
        background.runAll()
        main.runAll()
        assertTrue("app: the first request on mobile data asks", answers.first() is DownloadOutcome.NeedsConfirm)
        assertEquals("app: the second request for the same model goes ahead (the ask, then the yes)", 1, speech.entries.size)
    }
}
