package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.shared.models.ModelEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The voice phrases over the real keyword downloader, with fake fetches and queues run by hand: the press downloads
 * on a metered network and is not stopped there, nothing else ever fetches there, the row follows the download, and
 * the opening of the app starts the quiet download.
 */
internal class VoicePhrasesTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val fetches: MutableList<String> = ArrayList()
    private var metered = false
    private var switchOn = true
    private var installed = false
    private var trained = false
    private var broken = false
    private var dones = 0

    /** A fetch that writes [name] into the list, fails while [stops] says so or [broken] is set, and else puts the model on the phone. */
    private inner class FakeFetch(private val name: String, private val stops: () -> Boolean) : ModelInstallPort {
        override fun install(entry: ModelEntry): InstallOutcome {
            fetches.add("$name ${entry.id}")
            if (stops() || broken) return InstallOutcome.Refused("no", ModelInstaller.Refusal.FETCH_FAILED)
            installed = true
            return InstallOutcome.Installed
        }
    }

    /** A settings view that keeps the state it reads at each redraw, and the size and the press it gets. */
    private class FakeSettings : DownloadControl {
        val drawn: MutableList<Int> = ArrayList()
        var size: Int = 0
        var press: () -> Unit = {}
        private var read: () -> Int = { 0 }

        override fun refresh() {
            drawn.add(read())
        }

        override fun focusDownload(): Boolean = false

        override fun showPhrases(state: () -> Int, sizeMb: Int, onDownload: () -> Unit) {
            read = state
            size = sizeMb
            press = onDownload
        }
    }

    private val port = KeywordInstallPort(
        stopping = FakeFetch("stopping", cancelOnMetered { metered }),
        allowed = FakeFetch("allowed") { false },
    )
    private val downloader =
        keywordDownloaderOver(port, background, main, { metered }, QuietDownloadNotice { main.post { phrases.redraw() } })
    private val auto = KeywordAutoDownload({ installed }, { metered }) { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, onFinished) }
    private val phrases: VoicePhrases = VoicePhrases(
        downloader = downloader,
        installed = { installed },
        trained = { trained },
        metered = { metered },
        quietStart = { whenVoiceControlOn({ switchOn }) { auto.maybeStart() } },
        onDone = { dones += 1 },
    )
    private val settings = FakeSettings()

    private fun runQueues() {
        background.runAll()
        main.runAll()
    }

    @Test
    fun `a press on a metered network downloads at once and the metered reading does not stop it`() {
        metered = true
        phrases.showOn(settings)
        settings.press()
        assertEquals("app: the press hands one job to the background", 1, background.submitted)
        runQueues()
        assertEquals("app: the fetch is the one without the metered stop", listOf("allowed $KEYWORD_MODEL_ID"), fetches)
        assertEquals("app: the phrases are ready", DownloadControl.PHRASES_READY, phrases.state())
        assertEquals("app: the end of the download is told once, so listening can begin", 1, dones)
    }

    @Test
    fun `without a press nothing is fetched on a metered network`() {
        metered = true
        phrases.showOn(settings)
        phrases.onAppOpened()
        phrases.onAppOpened()
        runQueues()
        assertEquals("app: nothing handed to the background", 0, background.submitted)
        assertEquals("app: nothing fetched", emptyList<String>(), fetches)
        assertEquals("app: the row asks", DownloadControl.PHRASES_ASK, phrases.state())
    }

    @Test
    fun `the yes of a press is spent on its one download`() {
        metered = true
        broken = true
        phrases.download()
        runQueues()
        assertEquals("app: the pressed download ran and failed", listOf("allowed $KEYWORD_MODEL_ID"), fetches)
        broken = false
        phrases.onAppOpened()
        runQueues()
        assertEquals("app: the next quiet start uses no mobile data", 1, fetches.size)
        assertEquals("app: a failed download ends in the question again", DownloadControl.PHRASES_ASK, phrases.state())
        assertEquals("app: a failed download is not told as done", 0, dones)
    }

    @Test
    fun `a quiet download still stops when the network turns metered`() {
        phrases.onAppOpened()
        metered = true
        runQueues()
        assertEquals("app: the quiet fetch is the one with the metered stop", listOf("stopping $KEYWORD_MODEL_ID"), fetches)
        assertEquals("app: it did not install", DownloadControl.PHRASES_ASK, phrases.state())
    }

    @Test
    fun `the row is drawn again when the download begins and when it ends`() {
        phrases.showOn(settings)
        assertEquals("app: missing before the download", DownloadControl.PHRASES_MISSING, phrases.state())
        phrases.onAppOpened()
        assertEquals("app: the redraw waits for its post", emptyList<Int>(), settings.drawn)
        main.runAll()
        assertEquals("app: drawn as downloading", listOf(DownloadControl.PHRASES_DOWNLOADING), settings.drawn)
        runQueues()
        assertEquals("app: drawn as ready", listOf(DownloadControl.PHRASES_DOWNLOADING, DownloadControl.PHRASES_READY), settings.drawn)
    }

    @Test
    fun `a download that fails draws the row as missing again and the button tries again`() {
        broken = true
        phrases.showOn(settings)
        settings.press()
        main.runAll()
        runQueues()
        assertEquals("app: downloading, then missing", listOf(DownloadControl.PHRASES_DOWNLOADING, DownloadControl.PHRASES_MISSING), settings.drawn)
        broken = false
        settings.press()
        runQueues()
        assertEquals("app: the second press installs", DownloadControl.PHRASES_READY, phrases.state())
    }

    @Test
    fun `opening the app asks for the missing phrases once while the first download is open`() {
        phrases.onAppOpened()
        phrases.onAppOpened()
        assertEquals("app: one job for two openings", 1, background.submitted)
        runQueues()
        phrases.onAppOpened()
        assertEquals("app: installed phrases are not asked for again", 1, background.submitted)
    }

    @Test
    fun `opening the app with Voice control off starts nothing`() {
        switchOn = false
        phrases.onAppOpened()
        assertEquals("app: the switch is off", 0, background.submitted)
    }

    @Test
    fun `a trained model shows as ready on a phone without the shipped one`() {
        metered = true
        trained = true
        assertEquals("app: trained is ready", DownloadControl.PHRASES_READY, phrases.state())
    }

    @Test
    fun `the settings view gets the registry's size and a view with no row is left alone`() {
        phrases.showOn(Any())
        phrases.redraw()
        phrases.showOn(settings)
        assertEquals("app: the size of the download", phraseSizeMb(), settings.size)
    }
}
