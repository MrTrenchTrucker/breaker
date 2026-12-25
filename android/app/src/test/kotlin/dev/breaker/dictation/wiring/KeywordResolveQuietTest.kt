package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceReason
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.shared.models.ModelEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The voice phrases when their source is asked first: a download that starts by itself never says why it got no
 * model and is tried again, one the driver pressed for says it once, and mobile data carries no question nobody
 * pressed for. The real keyword downloader over a scripted source and a scripted install, with queues run by hand.
 */
internal class KeywordResolveQuietTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val asked: MutableList<String> = ArrayList()
    private val installs: MutableList<String> = ArrayList()
    private val answers: MutableList<DownloadOutcome> = ArrayList()
    private var metered = false
    private var installed = false
    private var dones = 0

    private val busy = SourceResult.Refused(SourceReason.GITHUB_BUSY, 7)
    private val busyWords = "GitHub is busy. Try again in 7 minutes."
    private val found = SourceResult.Resolved(ResolvedPin("https://example.invalid/phrases", "a".repeat(64), 17_626_723L, PinSource.SERVER), false)
    private var source: SourceResult = busy
    private var outcome: InstallOutcome = InstallOutcome.Installed

    /** A settings view that writes the state it draws, the bar and the reason it is given, in order. */
    private class FakeSettings(private val broken: Boolean = false) : DownloadControl {
        val told: MutableList<String> = ArrayList()
        var press: () -> Unit = {}
        private var read: () -> Int = { 0 }

        override fun refresh() {
            told.add("state ${read()}")
        }

        override fun focusDownload(): Boolean = false

        override fun showPhrases(state: () -> Int, sizeMb: Int, onDownload: () -> Unit) {
            read = state
            press = onDownload
        }

        override fun phrasesProgress(doneMb: Int, totalMb: Int) {
            told.add("$doneMb of $totalMb")
        }

        override fun phrasesStopped() {
            told.add("stopped")
        }

        override fun phrasesRefused(sentence: String?) {
            told.add("reason $sentence")
            if (broken) throw IllegalStateException("view broke")
        }

        fun reasons(): List<String> = told.filter { it.startsWith("reason") }
    }

    private val port = object : ModelInstallPort {
        override fun install(entry: ModelEntry): InstallOutcome {
            installs.add(entry.url)
            if (outcome is InstallOutcome.Installed) installed = true
            return outcome
        }
    }
    private val sources = ModelSources({ "http://breaker.example:8080" }, { { entry -> asked.add(entry.id); source } })
    private val downloader: ModelDownloader = keywordDownloaderOver(
        port, background, main, { metered },
        QuietDownloadNotice(KeywordBar.late { phrases }) { main.post { phrases.redraw() } }, sources,
    )
    private val auto = KeywordAutoDownload({ installed }, { metered }) { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, onFinished) }
    private val phrases: VoicePhrases = VoicePhrases(
        downloader = downloader,
        installed = { installed },
        trained = { false },
        metered = { metered },
        quietStart = { auto.maybeStart() },
        onDone = { dones += 1 },
    )
    private val settings = FakeSettings()

    /** Runs both queues until the download is over: the source, then the install, each with its answer. */
    private fun runQueues() = repeat(2) {
        background.runAll()
        main.runAll()
    }

    private fun quietStart() {
        phrases.onAppOpened()
        runQueues()
    }

    private fun press() {
        settings.press()
        runQueues()
    }

    @Test
    fun `the row says downloading and the bar stands at nothing done while the source is asked`() {
        phrases.showOn(settings)
        settings.press()
        settings.told.clear()
        main.runAll()
        assertEquals("app: drawn as downloading", listOf("state ${DownloadControl.PHRASES_DOWNLOADING}"), settings.told)
        assertEquals("app: the source has not even been asked", emptyList<String>(), asked)
        val later = FakeSettings()
        phrases.showOn(later)
        assertEquals("app: the bar is at its begin", listOf("0 of 0"), later.told)
    }

    @Test
    fun `a quiet download that gets no source says nothing and the next trigger asks again`() {
        phrases.showOn(settings)
        quietStart()
        assertEquals("app: the source was asked once", listOf(KEYWORD_MODEL_ID), asked)
        assertEquals("app: no reason on the row", emptyList<String>(), settings.reasons())
        assertEquals("app: the row is missing again", DownloadControl.PHRASES_MISSING, phrases.state())
        assertEquals("app: the bar was taken away", 1, settings.told.count { it == "stopped" })
        source = found
        quietStart()
        assertEquals("app: the next trigger asked again", 2, asked.size)
        assertEquals("app: and fetched what the source named", listOf(found.pin.url), installs)
        assertEquals("app: the phrases are ready", DownloadControl.PHRASES_READY, phrases.state())
    }

    @Test
    fun `on mobile data nothing that starts by itself asks the source`() {
        metered = true
        phrases.showOn(settings)
        quietStart()
        downloader.requestDownload(KEYWORD_MODEL_ID) { answers.add(it) } // the network turned metered after the start read it
        runQueues()
        assertEquals("app: no question on mobile data", emptyList<String>(), asked)
        assertEquals("app: nothing handed to the background", 0, background.submitted)
        assertEquals("app: the row and the bar were not touched", emptyList<String>(), settings.told)
        assertEquals("app: the request was answered", 1, answers.size)
    }

    @Test
    fun `a press that gets no source shows the reason once and the next press takes it away`() {
        metered = true
        phrases.showOn(settings)
        press()
        assertEquals("app: the press asks on mobile data too", 1, asked.size)
        assertEquals("app: cleared at the press, then the reason", listOf("reason null", "reason $busyWords"), settings.reasons())
        assertEquals("app: nothing was fetched", emptyList<String>(), installs)
        settings.told.clear()
        settings.press()
        assertEquals("app: gone at once, before any answer", "reason null", settings.told.first())
        runQueues()
        assertEquals("app: and said again when it is still so", listOf("reason null", "reason $busyWords"), settings.reasons())
    }

    @Test
    fun `the reason comes after the bar was taken away`() {
        phrases.showOn(settings)
        press()
        val stop = settings.told.indexOf("stopped")
        assertEquals("app: the row is free when the reason comes", "reason $busyWords", settings.told[stop + 1])
    }

    @Test
    fun `a quiet download that installs the phrases takes the reason of an earlier press away`() {
        phrases.showOn(settings)
        press()
        settings.told.clear()
        quietStart()
        assertEquals("app: a quiet refusal leaves the reason alone", emptyList<String>(), settings.reasons())
        source = found
        quietStart()
        assertEquals("app: installed, so the reason goes", listOf("reason null"), settings.reasons())
    }

    @Test
    fun `any other failure of a press says nothing on the row`() {
        source = found
        phrases.showOn(settings)
        for (failed in listOf(InstallOutcome.Refused("no", ModelInstaller.Refusal.FETCH_FAILED), InstallOutcome.NoSpace)) {
            outcome = failed
            press()
        }
        assertEquals("app: both installs ran", 2, installs.size)
        assertEquals("app: those sentences are about the speech model", listOf("reason null", "reason null"), settings.reasons())
    }

    @Test
    fun `a source that is busy during the fetch is told like one that was busy before`() {
        source = found
        outcome = InstallOutcome.Refused("Your server is busy. Try again in 2 minutes.", ModelInstaller.Refusal.SOURCE_BUSY)
        phrases.showOn(settings)
        press()
        assertEquals("app: the reason", "reason Your server is busy. Try again in 2 minutes.", settings.reasons().last())
    }

    @Test
    fun `the one who asked for the press gets the answer after the screen and the done call`() {
        phrases.showOn(settings)
        val seen: MutableList<String> = ArrayList()
        val listen = { answer: DownloadOutcome -> answers.add(answer); seen.add("${settings.reasons().last()}, $dones done"); Unit }
        phrases.download(listen)
        runQueues()
        source = found
        phrases.download(listen)
        runQueues()
        assertEquals("app: the refusal, then the end", listOf(DownloadOutcome.Failed(busyWords, true), DownloadOutcome.Done(KEYWORD_MODEL_ID)), answers)
        assertEquals("app: told after the screen and after the done call", listOf("reason $busyWords, 0 done", "reason null, 1 done"), seen)
    }

    @Test
    fun `a view that throws at the reason stops neither the answer nor the next press`() {
        val view = FakeSettings(broken = true)
        phrases.showOn(view)
        phrases.download { answers.add(it) }
        runQueues()
        source = found
        phrases.download { answers.add(it) }
        runQueues()
        assertEquals("app: both answers came", 2, answers.size)
        assertEquals("app: the second press installed", DownloadControl.PHRASES_READY, phrases.state())
    }
}
