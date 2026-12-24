package dev.breaker.dictation.wiring

import dev.breaker.dictation.ui.AboutControl
import dev.breaker.dictation.ui.screen.settings.ServerAddressStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/* The About screen's server lines over fakes: what is shown at once, what comes later, and what is dropped. */
class AboutServerWiringTest {

    private data class Shown(val address: String?, val connected: Boolean?, val version: String?)

    private class Control : AboutControl {
        val shown: MutableList<Shown> = ArrayList()
        override fun bind(onCheck: () -> Unit, onInstall: () -> Unit) = Unit
        override fun show(admin: Boolean, updateAvailable: Boolean, installReady: Boolean, checking: Boolean, installing: Boolean, failed: Boolean, upToDate: Boolean) = Unit
        override fun refresh() = Unit
        override fun showServer(address: String?, connected: Boolean?, version: String?) {
            shown.add(Shown(address, connected, version))
        }
    }

    private class Harness {
        val control = Control()
        val background = StatusQueuedBackground()
        val main = StatusQueuedMain()
        var status: ServerAddressStatus = ServerAddressStatus.Checking
        var measured: ServerAddressStatus = ServerAddressStatus.InUse("https://second.test")
        var first: String = "https://first.test"
        var version: String? = "v1"
        var measureThrows = false
        var versionThrows = false
        var versionAsks = 0

        val wiring = AboutServerWiring(
            control, background, main, { status }, { first },
            { if (measureThrows) throw IllegalStateException("no network"); status = measured },
            { versionAsks += 1; if (versionThrows) throw IllegalStateException("no reply"); version },
        )

        fun openAndRun() {
            wiring.open()
            background.runAll()
            main.runAll()
        }
    }

    @Test
    fun `the cache answer is shown at once, then the measured one, then the version`() {
        val h = Harness()
        h.openAndRun()
        assertEquals(
            listOf(
                Shown("https://first.test", null, null),
                Shown("https://second.test", true, null),
                Shown("https://second.test", true, "v1"),
            ),
            h.control.shown,
        )
    }

    @Test
    fun `nothing is measured or asked on the caller`() {
        val h = Harness()
        h.wiring.open()
        assertEquals(ServerAddressStatus.Checking, h.status)
        assertEquals(0, h.versionAsks)
        assertEquals(1, h.control.shown.size)
    }

    @Test
    fun `no address answering says not connected, with the first stored address, and asks no version`() {
        val h = Harness()
        h.measured = ServerAddressStatus.NoneAnswered
        h.openAndRun()
        assertEquals(Shown("https://first.test", false, null), h.control.shown.last())
        assertEquals(0, h.versionAsks)
    }

    @Test
    fun `without a stored address there is no address to show`() {
        val h = Harness()
        h.first = ""
        h.measured = ServerAddressStatus.Checking
        h.version = null
        h.openAndRun()
        assertEquals(listOf(Shown(null, null, null), Shown(null, null, null)), h.control.shown)
    }

    @Test
    fun `a measurement that throws keeps the cached answer and still asks the version`() {
        val h = Harness()
        h.measureThrows = true
        h.openAndRun()
        assertEquals(Shown("https://first.test", null, "v1"), h.control.shown.last())
    }

    @Test
    fun `a version ask that throws draws no version`() {
        val h = Harness()
        h.versionThrows = true
        h.openAndRun()
        assertEquals(2, h.control.shown.size)
        assertEquals(Shown("https://second.test", true, null), h.control.shown.last())
    }

    @Test
    fun `an answer that arrives after release draws nothing`() {
        val h = Harness()
        h.wiring.open()
        h.background.runAll()
        h.wiring.release()
        h.main.runAll()
        assertEquals(1, h.control.shown.size)
    }

    @Test
    fun `a background that cannot start leaves the cached answer`() {
        val h = Harness()
        h.background.refusal = IllegalStateException("no thread")
        h.wiring.open()
        assertEquals(listOf(Shown("https://first.test", null, null)), h.control.shown)
    }
}
