package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.core.port.UpdateChecker
import dev.breaker.dictation.updater.InstallReasons
import dev.breaker.dictation.updater.InstallResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * About closed and opened again while an install call runs. The screens share the answer holder, the main
 * post, the background and the checker, as the app's screens do. The checker runs a step of the test in the
 * middle of its install call, and the main post holds each block until the test runs it, so the test sets every order.
 */
class AboutInstallRunningWiringTest {

    /** A main post that holds each block until [runAll] or [runNext] runs it, in the order of the posts. */
    private class QueuedMain : MainPost {
        private val queue: MutableList<() -> Unit> = ArrayList()

        override fun post(block: () -> Unit) {
            queue.add(block)
        }

        fun runNext() {
            assertTrue("rig: no posted block to run", queue.isNotEmpty())
            queue.removeAt(0)()
        }

        fun runAll() {
            while (queue.isNotEmpty()) queue.removeAt(0)()
        }
    }

    /** A checker whose next install call runs [during] in its middle, and only that call. */
    private class MidCallChecker(private val offer: ReleaseInfo) : UpdateChecker {
        val installed: MutableList<ReleaseInfo> = ArrayList()
        var checks: Int = 0
        var during: () -> Unit = {}

        override fun check(force: Boolean): UpdateCheckResult? {
            checks += 1
            return UpdateCheckResult.Available(offer)
        }

        override fun install(release: ReleaseInfo) {
            installed.add(release)
            val step: () -> Unit = during
            during = {}
            step()
        }
    }

    private class Screen(val control: AboutInstallRefusalWiringTest.OrderedControl, val wiring: AboutControlWiring) {
        val last: AboutControlWiringTest.Show get() = control.shows.last()
        val refusedLine: Boolean get() = control.calls.last { it.startsWith("set ") } == "set true"

        fun tapInstall() = control.onInstall!!.invoke()

        fun tapCheck() = control.onCheck!!.invoke()
    }

    private class Rig {
        val kept: ReleaseInfo = ReleaseInfo("9.9.9", "https://example.test/breaker.apk", "aa", "bb")
        val main = QueuedMain()
        val background = AboutControlWiringTest.InlineBackground()
        val checker = MidCallChecker(kept)
        val answers = InstallAnswerRelay(main)

        /** Opens About and runs the posted blocks, so the kept release is on the screen. */
        fun open(): Screen {
            val control = AboutInstallRefusalWiringTest.OrderedControl()
            val wiring = AboutControlWiring(control, background, main, { checker }, { true }, answers, heldRelease = { kept })
            wiring.bind()
            main.runAll()
            return Screen(control, wiring)
        }

        /** Taps Install, closes that screen in the middle of the call, opens About again and runs [then] on it. */
        fun reopenDuringInstall(then: (Screen) -> Unit): Screen {
            val first: Screen = open()
            lateinit var second: Screen
            checker.during = {
                first.wiring.release()
                second = open()
                then(second)
            }
            first.tapInstall()
            return second
        }

        /** Opens About again during an install call that ends with the system dialog open, and runs the posted blocks. */
        fun reopenWithDialogOpen(): Screen {
            val screen: Screen = reopenDuringInstall { answers.report(InstallResult.Started) }
            main.runAll()
            return screen
        }

        /** Reports that the installer's session ended with [status], and runs the posted blocks. */
        fun finish(status: Int) {
            answers.reportFinished(status)
            main.runAll()
        }
    }

    @Test
    fun `a screen opened while an install runs shows installing from its first draw`() {
        Rig().reopenDuringInstall { screen ->
            assertTrue("reopened: the first draw says installing", screen.control.shows.first().installing)
            assertTrue("reopened: the kept release does not end the installing line", screen.last.installing)
            assertFalse("reopened: no draw offers the install row", screen.control.shows.any { it.installReady })
        }
    }

    @Test
    fun `a tap on a screen opened while an install runs starts no install`() {
        val rig = Rig()
        rig.reopenDuringInstall { it.tapInstall() }
        assertEquals("reopened tap: only the first install ran", 1, rig.checker.installed.size)
    }

    @Test
    fun `a tap on another open screen while an install runs starts no install`() {
        val rig = Rig()
        val other: Screen = rig.open()
        val first: Screen = rig.open()
        assertTrue("other screen: its row is offered before the tap", other.last.installReady)
        rig.checker.during = { other.tapInstall() }
        first.tapInstall()
        assertEquals("other screen: only the first install ran", 1, rig.checker.installed.size)
        assertFalse("other screen: a tap that starts nothing leaves no installing line", other.last.installing)
    }

    @Test
    fun `a check on a screen opened while an install runs starts no check and offers no install`() {
        val rig = Rig()
        rig.reopenDuringInstall { screen ->
            screen.tapCheck()
            rig.main.runAll()
            assertTrue("check: the screen says installing", screen.last.installing)
            assertFalse("check: the install row is not offered", screen.last.installReady)
        }
        assertEquals("check: no check ran", 0, rig.checker.checks)
    }

    @Test
    fun `a refusal reaches the screen opened while the install runs`() {
        val rig = Rig()
        val screen = rig.reopenDuringInstall { rig.answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED)) }
        rig.main.runAll()
        assertTrue("refusal: the screen shows the refusal line", screen.refusedLine)
        assertFalse("refusal: no failure and nothing running", screen.last.failed || screen.last.installing)
        assertTrue("refusal: the row is offered again", screen.last.installReady)
    }

    @Test
    fun `a thrown install reaches the screen opened while it runs and not the closed one`() {
        val rig = Rig()
        val first: Screen = rig.open()
        lateinit var second: Screen
        var drawn = 0
        rig.checker.during = {
            first.wiring.release()
            drawn = first.control.shows.size
            second = rig.open()
            throw IllegalStateException("the installer refused")
        }
        first.tapInstall()
        rig.main.runAll()
        assertTrue("thrown: the open screen shows the failure", second.last.failed)
        assertFalse("thrown: nothing runs", second.last.installing)
        assertTrue("thrown: the row is offered again", second.last.installReady)
        assertEquals("thrown: the closed screen draws nothing", drawn, first.control.shows.size)
    }

    @Test
    fun `a cancel reaches the screen opened while the install runs`() {
        val rig = Rig()
        val screen = rig.reopenDuringInstall {
            assertTrue("cancel: the screen says installing before the cancel", it.last.installing)
            rig.answers.report(InstallResult.Started)
            rig.answers.reportFinished(3)
        }
        rig.main.runAll()
        assertFalse("cancel: nothing runs and nothing failed", screen.last.installing || screen.last.failed || screen.refusedLine)
        assertTrue("cancel: the row is offered again", screen.last.installReady)
    }

    @Test
    fun `a call that ends with the system dialog open leaves the reopened screen free and a later failure is shown`() {
        val rig = Rig()
        val screen = rig.reopenDuringInstall {
            assertTrue("dialog: the screen says installing during the call", it.last.installing)
            rig.answers.report(InstallResult.Started)
        }
        rig.main.runAll()
        assertFalse("dialog: the screen is not stuck on installing", screen.last.installing)
        assertTrue("dialog: the row is offered", screen.last.installReady)
        rig.answers.reportFinished(1)
        rig.main.runAll()
        assertTrue("dialog: the failure of that install is shown", screen.last.failed)
    }

    @Test
    fun `a check that starts after the call takes no failure from that install`() {
        val rig = Rig()
        val screen: Screen = rig.reopenWithDialogOpen()
        rig.background.hold = true
        screen.tapCheck()
        rig.finish(1)
        assertTrue("check after the call: the check runs", screen.last.checking)
        assertFalse("check after the call: no failure is drawn over it", screen.last.failed)
    }

    @Test
    fun `a cancel that follows the failure of a watched install leaves the failure shown`() {
        val rig = Rig()
        val screen: Screen = rig.reopenWithDialogOpen()
        rig.finish(1)
        assertTrue("failure first: the failure is shown", screen.last.failed)
        rig.finish(3)
        assertTrue("failure first: the cancel does not clear it", screen.last.failed)
    }

    @Test
    fun `a failure that follows the cancel of a watched install is not drawn`() {
        val rig = Rig()
        val screen: Screen = rig.reopenWithDialogOpen()
        val drawn: Int = screen.control.shows.size
        rig.finish(3)
        assertEquals("cancel first: the watching screen takes the cancel", drawn + 1, screen.control.shows.size)
        rig.finish(1)
        assertFalse("cancel first: nothing failed on a screen where nothing runs", screen.last.failed)
        assertTrue("cancel first: the row is offered", screen.last.installReady)
    }

    @Test
    fun `a failure that follows the refusal of a watched install is not drawn`() {
        val rig = Rig()
        val screen: Screen = rig.reopenDuringInstall { rig.answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED)) }
        rig.main.runAll()
        assertTrue("refusal first: the refusal line is shown", screen.refusedLine)
        rig.finish(1)
        assertFalse("refusal first: nothing failed on a screen where nothing runs", screen.last.failed)
        assertTrue("refusal first: the refusal line stays", screen.refusedLine)
    }

    @Test
    fun `the end of a refused call does not free the row of the next install`() {
        val rig = Rig()
        val screen = rig.reopenDuringInstall { rig.answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED)) }
        rig.main.runNext()
        assertTrue("next install: the refusal offers the row", screen.last.installReady)
        screen.tapInstall()
        assertEquals("next install: the tap ran an install", 2, rig.checker.installed.size)
        rig.main.runAll()
        assertTrue("next install: the row says installing", screen.last.installing)
        assertFalse("next install: the row is not offered", screen.last.installReady)
    }

    @Test
    fun `a new tap installs after a thrown call and after a submit that throws`() {
        val rig = Rig()
        val screen: Screen = rig.open()
        rig.checker.during = { throw IllegalStateException("the installer refused") }
        screen.tapInstall()
        rig.main.runAll()
        rig.background.throwOnSubmit = true
        screen.tapInstall()
        assertTrue("freed: the refused submit is a failure", screen.last.failed)
        assertEquals("freed: the refused submit ran nothing", 1, rig.checker.installed.size)
        rig.background.throwOnSubmit = false
        screen.tapInstall()
        assertEquals("freed: the next tap ran an install", 2, rig.checker.installed.size)
    }

    @Test
    fun `a screen opened after the call of a closed screen ended offers the row and installs`() {
        val rig = Rig()
        val first: Screen = rig.open()
        rig.checker.during = { first.wiring.release() }
        first.tapInstall()
        rig.main.runAll()
        val second: Screen = rig.open()
        assertTrue("after the call: the row is offered", second.last.installReady && !second.last.installing)
        second.tapInstall()
        assertEquals("after the call: the tap ran an install", 2, rig.checker.installed.size)
    }
}
