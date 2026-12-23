package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mark of a running install call, and the report of the call's end through [InstallAnswerRelay]. */
class InstallRunningMarkTest {

    @Test
    fun `the mark is taken once and refuses a take until it is freed`() {
        val mark = InstallRunningMark()
        assertFalse("mark: a new mark is free", mark.held)
        assertTrue("mark: the first take holds it", mark.take())
        assertTrue("mark: it reads as held", mark.held)
        assertFalse("mark: a take while held is refused", mark.take())
        mark.free()
        assertFalse("mark: a freed mark is free", mark.held)
        assertTrue("mark: a freed mark is taken again", mark.take())
    }

    @Test
    fun `a free tells whether a screen watches the call`() {
        val mark = InstallRunningMark()
        assertFalse("watch: a free mark is not watched", mark.watch())
        assertTrue("watch: a watch takes nothing", mark.take())
        assertFalse("watch: a free without a watcher says so", mark.free())
        mark.take()
        assertTrue("watch: a held mark is watched", mark.watch())
        assertTrue("watch: a watched mark is watched again", mark.watch())
        assertFalse("watch: a take while watched is refused", mark.take())
        assertTrue("watch: a free with a watcher says so", mark.free())
        assertFalse("watch: the watcher is gone after the free", mark.held || mark.free())
    }

    @Test
    fun `the end of a call reaches the end listener until release`() {
        val answers = InstallAnswerRelay(AboutControlWiringTest.InlineMainPost())
        val seen: MutableList<Boolean> = ArrayList()
        answers.reportEnded(true)
        answers.listenEnded { seen.add(it) }
        answers.reportEnded(true)
        answers.reportEnded(false)
        answers.release()
        answers.reportEnded(true)
        assertEquals("end: the listener takes each end while it is set", listOf(true, false), seen)
    }

    @Test
    fun `an end that arrives late does not end the install that holds the mark`() {
        val control = AboutControlWiringTest.RecordingControl()
        val background = AboutControlWiringTest.InlineBackground()
        val main = AboutControlWiringTest.InlineMainPost()
        val checker = AboutControlWiringTest.ScriptedChecker()
        val answers = InstallAnswerRelay(main)
        val kept = ReleaseInfo("9.9.9", "https://example.test/breaker.apk", "aa", "bb")
        AboutControlWiring(control, background, main, { checker }, { false }, answers, heldRelease = { kept }).bind()
        background.hold = true
        control.onInstall!!.invoke()
        answers.reportEnded(true)
        assertTrue("late end: the row says installing", control.shows.last().installing)
        assertFalse("late end: no failure is shown", control.shows.last().failed)
    }
}
