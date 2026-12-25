package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceReason
import dev.breaker.dictation.stt.ondevice.SourceResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentence under a model that was not downloaded, as the app answers it for each row of Settings. The app keeps it
 * and not the screen, because Settings is built anew each time it is closed, after a training page and after a turn of
 * the phone. The real downloader runs over queues that are run by hand; [rows] is what a screen reads at that moment.
 */
internal class ModelRefusalTest {
    private val unreachable = "GitHub cannot be reached right now, so the model cannot be downloaded. Try again later."
    private val ask = "You are on mobile data. Tap Download again to use 489 MB."

    private var time = 5_000_000L
    private var metered = false
    private val file = SourceResult.Resolved(
        ResolvedPin("https://box.example/file", "ab".repeat(32), 488_000_001L, PinSource.GITHUB), fellBack = false,
    )
    private var answer: SourceResult = file
    private var installer = ModelFakeInstaller(InstallOutcome.Installed)
    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val sources = ModelSources({ "" }, { _ -> { answer } }, { time })

    /** What an open screen reads inside each call it gets, because it draws there. */
    private val readInside: MutableList<String> = ArrayList()
    private val screen = object : ModelDownloadNotice {
        override fun looking() { readInside.add("looking ${rows()}") }
        override fun downloading(sentence: String) { readInside.add("downloading ${rows()}") }
        override fun done() { readInside.add("done ${rows()}") }
        override fun failed(sentence: String) { readInside.add("failed ${rows()}") }
    }
    private val forwarder = ForwardingDownloadNotice(ModelRecordingNotice()).apply { setListener(screen) }
    private val downloader = ModelDownloader(
        installer = object : ModelInstallPort {
            override fun install(entry: dev.breaker.shared.models.ModelEntry): InstallOutcome = installer.install(entry)
        },
        selectedId = { "parakeet" },
        background = background,
        main = main,
        notice = forwarder,
        metered = { metered },
        sources = sources,
    )

    private fun rows(): Map<String, String> =
        listOf("small", "parakeet").mapNotNull { id -> sources.refusalFor(id)?.let { id to it } }.toMap()

    private fun runQueues() {
        while (background.queued + main.queued > 0) {
            background.runAll()
            main.runAll()
        }
    }

    private fun tryFor(id: String, from: SourceResult = answer) {
        answer = from
        downloader.requestDownload(id)
        runQueues()
    }

    private fun refused(reason: SourceReason, minutes: Int? = null) = SourceResult.Refused(reason, minutes)

    @Test
    fun `a refusal stands in the row of the pressed model only, whatever the reason was`() {
        tryFor("parakeet", refused(SourceReason.GITHUB_UNREACHABLE))
        assertEquals("app: the source refused", mapOf("parakeet" to unreachable), rows())
        installer = ModelFakeInstaller(InstallOutcome.NoSpace)
        tryFor("small", file)
        assertEquals("app: no space", mapOf("small" to ModelSentences.DOWNLOAD_NO_SPACE), rows())
        installer = ModelFakeInstaller(InstallOutcome.Refused("x", ModelInstaller.Refusal.FETCH_FAILED))
        tryFor("parakeet", file)
        assertEquals("app: the fetch failed", mapOf("parakeet" to ModelSentences.DOWNLOAD_FAILED), rows())
    }

    @Test
    fun `the ask on mobile data stands in the row, and the second press is the yes and takes it away at once`() {
        metered = true
        tryFor("parakeet")
        assertEquals("app: the ask", mapOf("parakeet" to ask), rows())
        downloader.requestDownload("parakeet")
        assertEquals("app: at the press, before anything ran", emptyMap<String, String>(), rows())
        runQueues()
        assertEquals("app: the yes was taken", 1, installer.entries.size)
        assertEquals("app: after the install", emptyMap<String, String>(), rows())
    }

    @Test
    fun `a press again takes the old refusal away, and the row then shows the one of now or none`() {
        tryFor("parakeet", refused(SourceReason.GITHUB_UNREACHABLE))
        assertEquals("app: the first refusal", mapOf("parakeet" to unreachable), rows())
        answer = refused(SourceReason.NOT_HOSTED)
        downloader.requestDownload("parakeet")
        assertEquals("app: at the press", emptyMap<String, String>(), rows())
        runQueues()
        assertEquals("app: the refusal of now", mapOf("parakeet" to "This model cannot be downloaded."), rows())
        tryFor("parakeet", file)
        assertEquals("app: after an install", emptyMap<String, String>(), rows())
    }

    @Test
    fun `a press on another model takes the refusal away and leaves its own in its own row`() {
        tryFor("parakeet", refused(SourceReason.GITHUB_UNREACHABLE))
        assertEquals("app: the first model", mapOf("parakeet" to unreachable), rows())
        metered = true
        answer = file
        downloader.requestDownload("small")
        assertEquals("app: at the press on the other one", emptyMap<String, String>(), rows())
        runQueues()
        assertEquals("app: the ask for the other one", mapOf("small" to ask), rows())
    }

    @Test
    fun `an open screen reads the refusal inside the call that ends the download, and none inside the search`() {
        tryFor("parakeet", refused(SourceReason.GITHUB_UNREACHABLE))
        metered = true
        tryFor("parakeet", file)
        tryFor("parakeet", file)
        assertEquals(
            "app: what the screen reads in each call",
            listOf(
                "looking {}", "failed {parakeet=$unreachable}",
                "looking {}", "failed {parakeet=$ask}",
                "looking {}", "downloading {}", "done {}",
            ),
            readInside,
        )
    }

    @Test
    fun `a screen that is opened again still reads the refusal, also when none was open as it came`() {
        downloader.requestDownload("parakeet")
        forwarder.setListener(null)
        answer = refused(SourceReason.GITHUB_UNREACHABLE)
        runQueues()
        repeat(3) { opening ->
            forwarder.setListener(object : ModelDownloadNotice by ModelRecordingNotice() {})
            assertEquals("app: opening ${opening + 1}", mapOf("parakeet" to unreachable), rows())
            forwarder.setListener(null)
        }
    }

    @Test
    fun `a wait gets shorter with the time and the sentence goes when it is over`() {
        val busy = { minutes: String -> mapOf("parakeet" to "GitHub is busy. Try again in $minutes.") }
        val since = time
        tryFor("parakeet", refused(SourceReason.GITHUB_BUSY, 7))
        assertEquals("app: at once", busy("7 minutes"), rows())
        for ((later, left) in listOf(59_999L to "7 minutes", 60_000L to "6 minutes", 360_001L to "1 minute", 419_999L to "1 minute")) {
            time = since + later
            assertEquals("app: $later ms later", busy(left), rows())
        }
        time = since + 420_000L
        assertEquals("app: the wait is over", emptyMap<String, String>(), rows())
        time = since - 3_600_000L
        assertEquals("app: a clock set back makes no wait longer", busy("7 minutes"), rows())
    }

    @Test
    fun `a server that is busy during the download is reckoned the same way, and other sentences do not grow old`() {
        installer = ModelFakeInstaller(InstallOutcome.Refused("Your server is busy. Try again in 3 minutes.", ModelInstaller.Refusal.SOURCE_BUSY))
        tryFor("parakeet")
        time += 60_000L
        assertEquals("app: one minute later", mapOf("parakeet" to "Your server is busy. Try again in 2 minutes."), rows())
        time += 120_000L
        assertEquals("app: the wait is over", emptyMap<String, String>(), rows())
        tryFor("parakeet", refused(SourceReason.GITHUB_UNREACHABLE))
        time += 86_400_000L
        assertEquals("app: a day later", mapOf("parakeet" to unreachable), rows())
    }

    @Test
    fun `a model that was deleted has no refusal, and any other delete leaves it`() {
        metered = true
        tryFor("parakeet")
        fun delete(id: String, removes: Boolean) = sources.forgettingDeleted { removes }.delete(id)
        assertTrue("app: another model is deleted", delete("small", removes = true))
        assertFalse("app: a delete that removes nothing", delete("parakeet", removes = false))
        assertEquals("app: the ask still stands", mapOf("parakeet" to ask), rows())
        assertTrue("app: the model itself is deleted", delete("parakeet", removes = true))
        assertEquals("app: the ask is gone", emptyMap<String, String>(), rows())
        tryFor("parakeet")
        assertEquals("app: its yes went with it, so the next press asks again", mapOf("parakeet" to ask), rows())
        assertEquals("app: nothing was loaded over mobile data", 0, installer.entries.size)
    }

    @Test
    fun `a press on another model takes the yes away together with the ask`() {
        metered = true
        tryFor("parakeet")
        tryFor("small", refused(SourceReason.GITHUB_UNREACHABLE))
        assertEquals("app: the ask for the first is gone", mapOf("small" to unreachable), rows())
        tryFor("parakeet", file)
        assertEquals("app: the first is asked for again", mapOf("parakeet" to ask), rows())
        assertEquals("app: nothing was loaded over mobile data", 0, installer.entries.size)
    }

    @Test
    fun `a yes that met a refusal is spent, because the ask is not on the screen any more`() {
        metered = true
        tryFor("parakeet")
        tryFor("parakeet", refused(SourceReason.GITHUB_UNREACHABLE))
        assertEquals("app: the refusal took the place of the ask", mapOf("parakeet" to unreachable), rows())
        tryFor("parakeet", file)
        assertEquals("app: asked again", mapOf("parakeet" to ask), rows())
        assertEquals("app: nothing was loaded over mobile data", 0, installer.entries.size)
    }
}
