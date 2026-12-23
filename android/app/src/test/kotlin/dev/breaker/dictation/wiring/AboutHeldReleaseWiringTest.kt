package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.updater.InstallReasons
import dev.breaker.dictation.updater.InstallResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The About screen shows a kept update without a check, over the fakes of [AboutControlWiringTest].
 * The ui module draws the Install row when an update is available and the install is ready, for any user,
 * and the Check row only for an admin; its own tests cover that rule, which this module cannot name.
 */
class AboutHeldReleaseWiringTest {

    private val kept: ReleaseInfo = ReleaseInfo("9.9.9", "https://example.test/breaker.apk", "aa", "bb")
    private val fresh: ReleaseInfo = ReleaseInfo("10.0.0", "https://example.test/fresh.apk", "cc", "dd")

    private inner class Rig(admin: Boolean, private val read: () -> ReleaseInfo?) {
        val control = AboutControlWiringTest.RecordingControl()
        val background = AboutControlWiringTest.InlineBackground()
        val main = AboutControlWiringTest.InlineMainPost()
        val checker = AboutControlWiringTest.ScriptedChecker()
        val answers = InstallAnswerRelay(main)
        var reads: Int = 0
        val wiring = AboutControlWiring(
            control, background, main, { checker }, { admin }, answers,
            heldRelease = {
                reads += 1
                read()
            },
        )
        val last: AboutControlWiringTest.Show get() = control.shows.last()
        val draws: Int get() = control.shows.size
    }

    @Test
    fun `a non-admin with a held update is offered the install without a check`() {
        val rig = Rig(admin = false) { kept }
        rig.wiring.bind()
        assertTrue("held: the update is offered", rig.last.updateAvailable)
        assertTrue("held: the install row is ready", rig.last.installReady)
        assertFalse("held: a non-admin stays a non-admin, so no Check row", rig.last.admin)
        assertFalse("held: nothing runs and nothing failed", rig.last.checking || rig.last.installing || rig.last.failed || rig.last.upToDate)
        assertEquals("held: no check runs", 0, rig.checker.calls)
    }

    @Test
    fun `a non-admin with nothing held is offered nothing`() {
        val rig = Rig(admin = false) { null }
        rig.wiring.bind()
        assertEquals("nothing held: the kept release is asked for", 1, rig.reads)
        assertEquals("nothing held: only the first draw", 1, rig.draws)
        assertFalse("nothing held: no row and no sentence", rig.last.updateAvailable || rig.last.installReady || rig.last.admin)
    }

    @Test
    fun `a tap on the row installs the held release`() {
        val rig = Rig(admin = false) { kept }
        rig.wiring.bind()
        rig.control.onInstall!!.invoke()
        assertEquals("install: one install ran", 1, rig.checker.installed.size)
        assertTrue("install: it takes the held release", rig.checker.installed[0] === kept)
        assertTrue("install: the row says installing", rig.last.installing)
        assertEquals("install: no check runs", 0, rig.checker.calls)
    }

    @Test
    fun `an admin with a held update keeps the check and is offered the install`() {
        val rig = Rig(admin = true) { kept }
        rig.wiring.bind()
        assertTrue("admin: both rows are offered", rig.last.admin && rig.last.updateAvailable && rig.last.installReady)
        rig.checker.result = UpdateCheckResult.Available(fresh)
        rig.control.onCheck!!.invoke()
        rig.control.onInstall!!.invoke()
        assertTrue("admin: the install takes the release of the check", rig.checker.installed.single() === fresh)
    }

    @Test
    fun `the kept release is read on the background after the first draw`() {
        val rig = Rig(admin = false) { kept }
        rig.background.hold = true
        rig.wiring.bind()
        assertEquals("read: the calling thread reads nothing", 0, rig.reads)
        assertEquals("read: one block is submitted", 1, rig.background.submissions)
        assertEquals("read: the first draw did not wait", 1, rig.draws)
        assertFalse("read: the first draw offers nothing", rig.last.installReady)
        rig.background.releaseNext()
        assertEquals("read: the answer went through the main thread", 1, rig.main.posts)
        assertTrue("read: the row follows the answer", rig.last.installReady)
    }

    @Test
    fun `a check that is running when the read ends wins`() {
        val rig = Rig(admin = true) { kept }
        rig.background.hold = true
        rig.wiring.bind()
        rig.control.onCheck!!.invoke()
        val drawn: Int = rig.draws
        rig.background.releaseNext()
        assertEquals("running check: the kept release draws nothing", drawn, rig.draws)
        assertTrue("running check: the row says checking", rig.last.checking)
        assertFalse("running check: nothing is offered", rig.last.updateAvailable)
    }

    @Test
    fun `a check that is finished when the read ends wins`() {
        val rig = Rig(admin = true) { kept }
        rig.background.hold = true
        rig.wiring.bind()
        rig.background.hold = false
        rig.checker.result = UpdateCheckResult.UpToDate("1.0.0")
        rig.control.onCheck!!.invoke()
        rig.background.releaseNext()
        assertTrue("finished check: its answer stays", rig.last.upToDate)
        assertFalse("finished check: the kept release is not offered", rig.last.updateAvailable || rig.last.installReady)
    }

    @Test
    fun `a closed screen draws nothing`() {
        val rig = Rig(admin = false) { kept }
        rig.background.hold = true
        rig.wiring.bind()
        rig.wiring.release()
        rig.background.releaseNext()
        assertEquals("closed: only the first draw", 1, rig.draws)
    }

    @Test
    fun `a read that throws leaves the screen as it is`() {
        val rig = Rig(admin = false) { throw IllegalStateException("the store refused") }
        rig.background.hold = true
        rig.wiring.bind()
        rig.background.releaseNext()
        assertEquals("throwing read: only the first draw", 1, rig.draws)
        assertFalse("throwing read: no failure is shown", rig.last.failed)
    }

    @Test
    fun `a background that refuses the read leaves the screen as it is`() {
        val rig = Rig(admin = false) { kept }
        rig.background.throwOnSubmit = true
        rig.wiring.bind()
        assertEquals("refused submit: only the first draw", 1, rig.draws)
        assertFalse("refused submit: no failure is shown", rig.last.failed)
    }

    @Test
    fun `a refused install asks again and the next tap installs the newer kept release`() {
        var offer: ReleaseInfo = kept
        val rig = Rig(admin = false) { offer }
        rig.wiring.bind()
        rig.control.onInstall!!.invoke()
        offer = fresh
        rig.answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED))
        assertEquals("refused install: the kept release is asked for again", 2, rig.reads)
        assertTrue("refused install: the row stays offered", rig.last.updateAvailable && rig.last.installReady)
        rig.control.onInstall!!.invoke()
        assertTrue("refused install: the first tap took the release on the screen", rig.checker.installed[0] === kept)
        assertTrue("refused install: the next tap takes the newer one", rig.checker.installed[1] === fresh)
    }

    @Test
    fun `a refused install after a check on the screen asks again too`() {
        var offer: ReleaseInfo? = null
        val rig = Rig(admin = true) { offer }
        rig.wiring.bind()
        rig.checker.result = UpdateCheckResult.Available(kept)
        rig.control.onCheck!!.invoke()
        rig.control.onInstall!!.invoke()
        offer = fresh
        rig.answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED))
        rig.control.onInstall!!.invoke()
        assertTrue("refused after a check: the next tap takes the newer one", rig.checker.installed.last() === fresh)
    }

    @Test
    fun `a refused install with nothing kept leaves the row and its release`() {
        var offer: ReleaseInfo? = kept
        val rig = Rig(admin = false) { offer }
        rig.wiring.bind()
        rig.control.onInstall!!.invoke()
        offer = null
        rig.answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED))
        assertEquals("nothing kept: the kept release is asked for again", 2, rig.reads)
        assertTrue("nothing kept: the row stays offered", rig.last.updateAvailable && rig.last.installReady)
        rig.control.onInstall!!.invoke()
        assertTrue("nothing kept: the next tap takes the same release", rig.checker.installed[1] === kept)
    }

    @Test
    fun `the refusal line stays after the second read is drawn`() {
        val control = AboutInstallRefusalWiringTest.OrderedControl()
        val main = AboutControlWiringTest.InlineMainPost()
        val checker = AboutControlWiringTest.ScriptedChecker()
        val answers = InstallAnswerRelay(main)
        AboutControlWiring(control, AboutControlWiringTest.InlineBackground(), main, { checker }, { false }, answers, heldRelease = { kept }).bind()
        control.onInstall!!.invoke()
        val drawn: Int = control.shows.size
        answers.report(InstallResult.Refused(InstallReasons.NOT_STARTED))
        assertEquals("refusal line: the refusal draws, then the read draws", drawn + 2, control.shows.size)
        assertEquals("refusal line: the last draw carries it", listOf("set true", "show"), control.calls.takeLast(2))
    }
}
