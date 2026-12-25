package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceReason
import dev.breaker.dictation.stt.ondevice.SourceResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a screen is told when it comes back: a download goes on while no screen is open, so a screen that opens stands
 * where the download stands, and an end that no screen heard is told once. Without that a page keeps its moving bar
 * for good, with no words and no button.
 */
internal class MissedDownloadCallTest {

    private class Heard : ModelDownloadNotice {
        val calls: MutableList<String> = ArrayList()
        override fun looking() { calls.add("looking") }
        override fun downloading(sentence: String) { calls.add("downloading:$sentence") }
        override fun progress(sentence: String, doneMb: Int, totalMb: Int) { calls.add("progress:$sentence:$doneMb:$totalMb") }
        override fun done() { calls.add("done") }
        override fun failed(sentence: String) { calls.add("failed:$sentence") }
    }

    private class Broken : ModelDownloadNotice {
        override fun looking() = broken()
        override fun downloading(sentence: String) = broken()
        override fun progress(sentence: String, doneMb: Int, totalMb: Int) = broken()
        override fun done() = broken()
        override fun failed(sentence: String) = broken()
        private fun broken(): Unit = throw IllegalStateException("screen broke")
    }

    private val notifications = Heard()
    private val forwarder = ForwardingDownloadNotice(notifications)

    /** Opens a new screen and answers what it is told at that moment. */
    private fun opened(): Heard = Heard().also { forwarder.setListener(it) }

    private fun close() = forwarder.setListener(null)

    @Test
    fun `a refusal that no screen heard is told to the next one, once and with its sentence`() {
        val first = opened()
        forwarder.looking()
        close()
        forwarder.failed("GitHub is busy. Try again in 7 minutes.")
        assertEquals("app: the closed screen heard only the search", listOf("looking"), first.calls)
        assertEquals("app: the screen that comes back", listOf("failed:GitHub is busy. Try again in 7 minutes."), opened().calls)
        close()
        assertEquals("app: the one after it", emptyList<String>(), opened().calls)
        assertEquals("app: the notification, once", listOf("failed:GitHub is busy. Try again in 7 minutes."), notifications.calls)
    }

    @Test
    fun `an end that a screen heard is not told again`() {
        opened()
        forwarder.downloading("one")
        forwarder.failed("boom")
        close()
        assertEquals("app: after a refusal that was heard", emptyList<String>(), opened().calls)
        forwarder.downloading("two")
        forwarder.done()
        close()
        assertEquals("app: after a good end that was heard", emptyList<String>(), opened().calls)
    }

    @Test
    fun `a good end that no screen heard is told once, so the old progress line goes`() {
        opened()
        forwarder.progress("120 of 366", 120, 366)
        close()
        forwarder.done()
        assertEquals("app: the screen that comes back", listOf("done"), opened().calls)
        close()
        assertEquals("app: the one after it", emptyList<String>(), opened().calls)
    }

    @Test
    fun `a new screen stands where the running download stands, each time`() {
        forwarder.looking()
        assertEquals("app: during the search", listOf("looking"), opened().calls)
        forwarder.downloading("from GitHub")
        assertEquals("app: at the start", listOf("downloading:from GitHub"), opened().calls)
        close()
        forwarder.progress("5 of 366", 5, 366)
        forwarder.progress("120 of 366", 120, 366)
        assertEquals("app: the last amount only", listOf("progress:120 of 366:120:366"), opened().calls)
        close()
        assertEquals("app: and again, as long as it runs", listOf("progress:120 of 366:120:366"), opened().calls)
        assertEquals("app: no notification is shown twice", listOf("downloading:from GitHub", "progress:5 of 366:5:366", "progress:120 of 366:120:366"), notifications.calls)
    }

    @Test
    fun `a missed refusal is gone once another download began, however that one ends`() {
        forwarder.failed("old")
        forwarder.looking()
        val during = opened()
        assertEquals("app: the new search, not the old sentence", listOf("looking"), during.calls)
        forwarder.downloading("new")
        forwarder.done()
        close()
        assertEquals("app: after a good end that was heard", emptyList<String>(), opened().calls)
        close()
        forwarder.failed("old")
        forwarder.looking()
        forwarder.done()
        assertEquals("app: after a good end that was missed", listOf("done"), opened().calls)
    }

    @Test
    fun `a screen that throws hurts neither the download nor the opening of the screen`() {
        forwarder.setListener(Broken())
        forwarder.looking()
        forwarder.downloading("one")
        forwarder.progress("5 of 366", 5, 366)
        forwarder.failed("boom")
        forwarder.downloading("two")
        forwarder.setListener(Broken())
        forwarder.done()
        close()
        forwarder.failed("missed")
        forwarder.setListener(Broken())
        assertEquals("app: a call that broke the screen is not told to the next one", emptyList<String>(), opened().calls)
        assertEquals("app: the notification got everything", listOf("downloading:one", "progress:5 of 366:5:366", "failed:boom", "downloading:two", "done", "failed:missed"), notifications.calls)
    }

    @Test
    fun `the ask and the refusal of a real download reach a screen that was away`() {
        val background = ModelQueueBackground()
        val main = ModelQueueMain()
        val pin = ResolvedPin("https://box.example/file", "ab".repeat(32), 498_000_001L, PinSource.SERVER)
        var answer: SourceResult = SourceResult.Resolved(pin, fellBack = false)
        val downloader = ModelDownloader(
            installer = ModelFakeInstaller(InstallOutcome.Installed),
            selectedId = { "parakeet" },
            background = background,
            main = main,
            notice = forwarder,
            metered = { true },
            sources = ModelSources({ "" }, { _ -> { answer } }),
        )
        fun awayDuringTheSearch(): List<String> {
            opened()
            downloader.requestDownload()
            close()
            background.runAll()
            main.runAll()
            return opened().calls
        }
        assertEquals("app: the ask on mobile data", listOf("failed:You are on mobile data. Tap Download again to use 499 MB."), awayDuringTheSearch())
        answer = SourceResult.Refused(SourceReason.SERVER_FETCHING)
        assertEquals("app: a refusal", listOf("failed:Your server is still getting this model. Try again in a few minutes."), awayDuringTheSearch())
    }
}
