package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The phone can change its network while the app looks for a model. What counts for the mobile-data rule is the network
 * at the moment the source is found, right before the download would begin, not the one at the press.
 */
internal class MeteredWhenFoundTest {
    private val wifi: () -> Boolean = { false }
    private val mobileData: () -> Boolean = { true }
    private val broken: () -> Boolean = { throw IllegalStateException("no reading") }

    /** One phone: [network] is what a reading says now, and [whenFound] is what it says once the source has answered. */
    private class Phone(var network: () -> Boolean, private val whenFound: () -> Boolean, asks: Boolean = true) {
        private val background = ModelQueueBackground()
        private val main = ModelQueueMain()
        private val installer = ModelFakeInstaller(InstallOutcome.Installed)
        private val pin = ResolvedPin("https://box.example/file", "ab".repeat(32), 488_000_001L, PinSource.GITHUB)
        private val find: () -> SourceResult = {
            network = whenFound
            SourceResult.Resolved(pin, fellBack = false)
        }
        private val downloader = ModelDownloader(
            installer = installer,
            selectedId = { "parakeet" },
            background = background,
            main = main,
            notice = ModelRecordingNotice(),
            metered = { network() },
            askOnMetered = asks,
            sources = ModelSources({ "" }, { _ -> { find() } }),
        )

        /** Presses Download, lets everything run, and answers how it ended and how many downloads began so far. */
        fun press(): String {
            val ends = ArrayList<DownloadOutcome>()
            downloader.requestDownload("parakeet") { ends.add(it) }
            while (background.queued + main.queued > 0) {
                background.runAll()
                main.runAll()
            }
            val end = ends.single()
            return (if (end is DownloadOutcome.NeedsConfirm) "stops at ${end.mb} MB" else end.toString()) + ", loaded ${installer.entries.size}"
        }
    }

    private val loadedOnce = "${DownloadOutcome.Done("parakeet")}, loaded 1"

    @Test
    fun `Wi-Fi at the press and mobile data when the source is found asks, and only the second press loads`() {
        val phone = Phone(wifi, whenFound = mobileData)
        assertEquals("app: the network of now counts", "stops at 489 MB, loaded 0", phone.press())
        assertEquals("app: the second press is the yes", loadedOnce, phone.press())
    }

    @Test
    fun `a downloader that never asks stops there too, each time, and loads on Wi-Fi`() {
        val phone = Phone(wifi, whenFound = mobileData, asks = false)
        assertEquals("app: nothing is loaded", "stops at 489 MB, loaded 0", phone.press())
        phone.network = wifi
        assertEquals("app: the first press left no yes", "stops at 489 MB, loaded 0", phone.press())
        assertEquals("app: Wi-Fi all the time", loadedOnce, Phone(wifi, whenFound = wifi, asks = false).press())
    }

    @Test
    fun `mobile data at the press and Wi-Fi when the source is found loads without an ask`() {
        assertEquals("app: the reading at the press does not count", loadedOnce, Phone(mobileData, whenFound = wifi).press())
    }

    @Test
    fun `a reading that breaks when the source is found counts as mobile data`() {
        val phone = Phone(wifi, whenFound = broken)
        assertEquals("app: no reading asks", "stops at 489 MB, loaded 0", phone.press())
        assertEquals("app: the second press is the yes", loadedOnce, phone.press())
    }
}
