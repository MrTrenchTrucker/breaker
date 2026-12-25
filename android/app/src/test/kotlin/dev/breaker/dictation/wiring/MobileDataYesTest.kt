package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.SourceResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When a press loads a speech model over mobile data. That costs the driver money, so it needs a yes, and a yes is a
 * press on Download while the ask for that very model stands on the screen. Every screen draws what the app keeps, so
 * here [Phone.sees] is what the app keeps; that each new screen draws it is held in the ui module by AskStandsTest.
 * The voice phrases never ask and never load on mobile data by themselves: KeywordNeverAsksOnMobileDataTest.
 */
internal class MobileDataYesTest {
    /** One phone: a downloader over queues that are run by hand. */
    private class Phone {
        var mobileData = true
        val background = ModelQueueBackground()
        val main = ModelQueueMain()
        val installer = ModelFakeInstaller(InstallOutcome.Installed)
        val pin = ResolvedPin("https://box.example/file", "ab".repeat(32), 488_000_001L, PinSource.GITHUB)
        val sources = ModelSources({ "" }, { _ -> { SourceResult.Resolved(pin, fellBack = false) } })
        val screens = ForwardingDownloadNotice(ModelRecordingNotice())
        val downloader = ModelDownloader(
            installer = installer,
            selectedId = { "parakeet" },
            background = background,
            main = main,
            notice = screens,
            metered = { mobileData },
            sources = sources,
        )

        fun press(id: String): String {
            val before = installer.entries.size
            downloader.requestDownload(id)
            runQueues()
            return if (installer.entries.size > before) "loads" else "asks"
        }

        fun runQueues() {
            while (background.queued + main.queued > 0) {
                background.runAll()
                main.runAll()
            }
        }

        /** The app is left and opened again: the old screen is gone and a new one reads what is kept. */
        fun awayAndBack() {
            screens.setListener(null)
            screens.setListener(object : ModelDownloadNotice by ModelRecordingNotice() {})
            sees("parakeet")
        }

        fun sees(id: String): String? = sources.refusalFor(id)
    }

    private val ask = "You are on mobile data. Tap Download again to use 489 MB."

    @Test
    fun `a press loads over mobile data only as the yes to the ask that stands for that model`() {
        Phone().run {
            assertEquals("app: ask A, press A", listOf("asks", "loads"), listOf(press("parakeet"), press("parakeet")))
            assertEquals("app: the yes was for one download", "asks", press("parakeet"))
        }
        Phone().run {
            assertEquals("app: ask A, press B, press A", listOf("asks", "asks", "asks"), listOf(press("parakeet"), press("small"), press("parakeet")))
        }
        Phone().run {
            val first = press("parakeet")
            mobileData = false
            assertEquals("app: ask A, the network is free, press A", listOf("asks", "loads"), listOf(first, press("parakeet")))
            mobileData = true
            assertEquals("app: the free download left no yes", "asks", press("parakeet"))
        }
        Phone().run {
            press("parakeet")
            awayAndBack()
            assertEquals("app: ask A, away and back: the ask still stands", ask, sees("parakeet"))
            assertEquals("app: so the press is the yes", "loads", press("parakeet"))
        }
        Phone().run {
            downloader.requestDownload("parakeet")
            screens.setListener(null)
            runQueues()
            awayAndBack()
            assertEquals("app: A pressed, left while the source is asked, the ask came later: it stands", ask, sees("parakeet"))
            assertEquals("app: so the press is the yes, not another ask", "loads", press("parakeet"))
        }
        Phone().run {
            press("parakeet")
            sources.forgettingDeleted { true }.delete("parakeet")
            awayAndBack()
            assertEquals("app: ask A, away and back: the ask does not stand any more", null, sees("parakeet"))
            assertEquals("app: so the press asks", "asks", press("parakeet"))
        }
    }
}
