package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The keyword model is downloaded by itself (issue #16): through the speech model's downloader over the keyword
 * list, never on mobile data, once per open request, and again after a failure. The queues are run by hand, so
 * the order is exact.
 */
internal class KeywordAutoDownloadTest {

    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val installer = ModelFakeInstaller(InstallOutcome.Installed)
    private var installed = false
    private var metered = false
    private var meteredThrows = false
    private val meteredReader: () -> Boolean = { if (meteredThrows) throw IllegalStateException("no reading") else metered }

    private val downloader = keywordDownloaderFor(installer, background, main, meteredReader)
    private val auto = KeywordAutoDownload(
        installed = { installed },
        metered = meteredReader,
        request = { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, onFinished) },
    )

    private fun runQueues() {
        background.runAll()
        main.runAll()
    }

    @Test
    fun `the keyword entry resolves through the keyword list only`() {
        assertSame("app: the keyword id is the registry's keyword entry", ModelRegistry.KWS_GIGASPEECH_3M, keywordEntryFor(KEYWORD_MODEL_ID))
        assertNull("app: a speech id is not a keyword entry", keywordEntryFor("small"))
        assertNull("app: the keyword id is not a speech entry", ModelRegistry.byId(KEYWORD_MODEL_ID))
    }

    @Test
    fun `a missing keyword model on an unmetered network is installed from the registry's keyword entry`() {
        auto.maybeStart()
        runQueues()
        assertEquals("app: one install of the keyword entry", listOf(ModelRegistry.KWS_GIGASPEECH_3M), installer.entries)
    }

    @Test
    fun `an installed keyword model is not downloaded again`() {
        installed = true
        auto.maybeStart()
        runQueues()
        assertEquals("app: nothing handed to the background", 0, background.submitted)
        assertEquals("app: nothing installed", 0, installer.entries.size)
    }

    @Test
    fun `on mobile data nothing starts and nothing is asked`() {
        metered = true
        auto.maybeStart()
        auto.maybeStart()
        runQueues()
        assertEquals("app: nothing handed to the background on mobile data", 0, background.submitted)
        assertEquals("app: two triggers on mobile data never count as a yes", 0, installer.entries.size)
    }

    @Test
    fun `a metered reading that throws counts as mobile data`() {
        meteredThrows = true
        auto.maybeStart()
        runQueues()
        assertEquals("app: a broken reading starts nothing", 0, background.submitted)
    }

    @Test
    fun `the next trigger on an unmetered network downloads it`() {
        metered = true
        auto.maybeStart()
        metered = false
        auto.maybeStart()
        runQueues()
        assertEquals("app: installed once the network is not metered", 1, installer.entries.size)
    }

    @Test
    fun `a second trigger while the first request is open starts nothing`() {
        auto.maybeStart()
        auto.maybeStart()
        runQueues()
        assertEquals("app: one install for two triggers", 1, installer.entries.size)
        assertEquals("app: one job on the background", 1, background.submitted)
    }

    @Test
    fun `a failed download is tried again at the next trigger`() {
        val failing = ModelFakeInstaller(InstallOutcome.Refused("no", ModelInstaller.Refusal.FETCH_FAILED), InstallOutcome.Installed)
        val d = keywordDownloaderFor(failing, background, main, meteredReader)
        val a = KeywordAutoDownload({ installed }, meteredReader) { cb -> d.requestDownload(KEYWORD_MODEL_ID, cb) }
        a.maybeStart()
        runQueues()
        a.maybeStart()
        runQueues()
        assertEquals("app: the second trigger installs again after the failure", 2, failing.entries.size)
    }

    @Test
    fun `no second request is made until the first one is answered`() {
        val open = ArrayList<(DownloadOutcome) -> Unit>()
        val a = KeywordAutoDownload({ false }, { false }) { cb -> open.add(cb) }
        a.maybeStart()
        a.maybeStart()
        assertEquals("app: one request while the first is unanswered", 1, open.size)
        open.single()(DownloadOutcome.Failed("x"))
        a.maybeStart()
        assertEquals("app: the answer frees the next trigger", 2, open.size)
    }

    @Test
    fun `a request that throws leaves the next trigger free`() {
        var calls = 0
        val a = KeywordAutoDownload({ false }, { false }) { calls++; throw IllegalStateException("refused") }
        a.maybeStart()
        a.maybeStart()
        assertEquals("app: the second trigger requests again", 2, calls)
    }

    @Test
    fun `a keyword download that ends Done never becomes the speech model in use`() {
        val store = MemorySettings()
        val writer = ModelSelectWriter(store) { true }
        selectOnDone(writer)(DownloadOutcome.Done(KEYWORD_MODEL_ID))
        assertEquals("app: the speech model in use is unchanged", "small", store.load().modelSize)
    }

    @Test
    fun `thenOnDone runs the follow-up after Done only`() {
        val log = ArrayList<String>()
        val chained = thenOnDone({ log.add("first") }) { log.add("then") }
        chained(DownloadOutcome.Failed("x"))
        chained(DownloadOutcome.AlreadyRunning)
        chained(DownloadOutcome.Done("small"))
        assertEquals("app: the follow-up runs once, after Done", listOf("first", "first", "first", "then"), log)
    }

    @Test
    fun `thenOnDone still runs the follow-up when the first callback throws`() {
        var then = 0
        val chained = thenOnDone({ throw IllegalStateException("broke") }) { then++ }
        try {
            chained(DownloadOutcome.Done("small"))
        } catch (e: IllegalStateException) {
            // The first callback's failure is the caller's; the downloader catches it.
        }
        assertEquals("app: the keyword trigger is not lost to a failing callback", 1, then)
    }

    private class MemorySettings : SettingsStore {
        private var settings = AppSettings()
        override fun load(): AppSettings = settings
        override fun save(settings: AppSettings) {
            this.settings = settings
        }
    }
}
