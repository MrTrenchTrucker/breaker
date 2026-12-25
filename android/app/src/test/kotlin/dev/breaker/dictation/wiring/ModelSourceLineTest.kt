package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** The words the app shows about where a speech model comes from, by their literal text, and who is told of the search. */
internal class ModelSourceLineTest {

    @Test
    fun `the downloading sentence names the source and the size`() {
        assertEquals("app: from the server", "Downloading the speech model from your Breaker server (498 MB)...", ModelSentences.downloadingFrom(PinSource.SERVER, 498))
        assertEquals("app: from GitHub", "Downloading the speech model from GitHub (k2-fsa/sherpa-onnx) (489 MB)...", ModelSentences.downloadingFrom(PinSource.GITHUB, 489))
        assertEquals("app: a registry size is named as GitHub's", "Downloading the speech model from GitHub (k2-fsa/sherpa-onnx) (366 MB)...", ModelSentences.downloadingFor(349))
    }

    @Test
    fun `the ask rounds a size up, so it never names less than is used`() {
        assertEquals("app: the size in the ask", listOf(488, 489, 489, 1), listOf(488_000_000L, 488_000_001L, 488_343_609L, 1L).map { ModelSentences.askMb(it) })
        assertEquals("app: the ask", "You are on mobile data. Tap Download again to use 489 MB.", ModelSentences.meteredForMb(489))
        assertEquals("app: the ask for a registry size", ModelSentences.meteredForMb(366), ModelSentences.meteredFor(349))
    }

    @Test
    fun `the source line of a model says the server, GitHub, or that the server did not answer`() {
        val sources = ModelSources({ "" }, { _ -> { error("app: no source is asked here") } })
        val pin = ResolvedPin("https://box.example/file", "a".repeat(64), 1L, PinSource.SERVER)
        sources.started("one", SourceResult.Resolved(pin, fellBack = false))
        sources.started("two", SourceResult.Resolved(pin.copy(source = PinSource.GITHUB), fellBack = false))
        sources.started("three", SourceResult.Resolved(pin.copy(source = PinSource.GITHUB), fellBack = true))
        assertEquals(
            "app: the three lines",
            listOf("From your server", "From GitHub (k2-fsa/sherpa-onnx)", "Your server could not give this model, so it came from GitHub (k2-fsa/sherpa-onnx)."),
            listOf("one", "two", "three").map { sources.lineFor(it) },
        )
    }

    @Test
    fun `a busy source is named word for word in the notification and in the launcher line`() {
        val sentences = listOf("Your server is busy. Try again in 3 minutes.", "GitHub is busy. Try again in 1 minute.")
        for (sentence in sentences) {
            val notifications = ModelRecordingNotice()
            val launcherLine = ModelRecordingNotice()
            val background = ModelQueueBackground()
            val main = ModelQueueMain()
            ModelDownloader(
                installer = InstallerPort { ModelInstaller.InstallResult.Refused(ModelInstaller.Refusal.SOURCE_BUSY, sentence, waitMinutes = 3) },
                selectedId = { "small" },
                lookup = { id -> modelEntryFor(id) },
                background = background,
                main = main,
                notice = ForwardingDownloadNotice(notifications).apply { setListener(launcherLine) },
                metered = { false },
            ).requestDownload()
            background.runAll()
            main.runAll()
            assertEquals("app: the notification ends with the busy sentence", "failed:$sentence", notifications.log.last())
            assertEquals("app: the launcher line ends with the busy sentence", "failed:$sentence", launcherLine.log.last())
        }
    }

    @Test
    fun `the search moves the open screen and shows no notification`() {
        class Counting : ModelDownloadNotice {
            var searches = 0
            override fun looking() { searches += 1 }
            override fun downloading(sentence: String) {}
            override fun done() {}
            override fun failed(sentence: String) {}
        }
        val notifications = Counting()
        val screen = Counting()
        val forwarder = ForwardingDownloadNotice(notifications)
        forwarder.setListener(screen)
        forwarder.looking()
        assertEquals("app: the open screen is told", 1, screen.searches)
        assertEquals("app: the notification is not, there are no words yet", 0, notifications.searches)
    }
}
