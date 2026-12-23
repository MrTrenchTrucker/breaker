package dev.breaker.dictation.ui.screen.changepassword

import dev.breaker.dictation.ui.ChangePasswordControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangePasswordLostResultsTest {

    /** The line a new handler shows after the change is done with [lostResults] results lost. */
    private fun lineAfter(lostResults: Int): String? {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        handler.busy()
        handler.done(lostResults)
        return handler.current().line()
    }

    @Test
    fun `a single lost result is told after the done line`() {
        assertEquals(
            "Your password is changed. Your other devices are signed out. " +
                "1 agent result could not be saved and was lost.",
            lineAfter(1),
        )
    }

    @Test
    fun `several lost results are told with their number after the done line`() {
        assertEquals(
            "Your password is changed. Your other devices are signed out. " +
                "3 agent results could not be saved and were lost.",
            lineAfter(3),
        )
    }

    @Test
    fun `no lost result gives the plain done state`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        assertEquals(ChangePasswordState.Done, handler.done(0))
        assertEquals(ChangePasswordTexts.DONE, handler.current().line())
    }

    @Test
    fun `a negative number gives the plain done state`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        assertEquals(ChangePasswordState.Done, handler.done(-1))
        assertEquals(ChangePasswordTexts.DONE, handler.current().line())
    }

    @Test
    fun `the name of the state with lost results carries no text`() {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        assertEquals("DoneWithLostResults", handler.done(3).toString())
    }

    @Test
    fun `a control without its own answer for lost results answers done`() {
        var doneCalls = 0
        val control = object : ChangePasswordControl {
            override fun refresh() = Unit
            override fun busy() = Unit
            override fun held() = Unit
            override fun done() {
                doneCalls++
            }
            override fun wrongCurrent() = Unit
            override fun signInAgain() = Unit
            override fun failed(line: String?) = Unit
        }
        control.done(3)
        assertEquals(1, doneCalls)
    }

    @Test
    fun `the view wipes the boxes and draws the handler's state when results are lost`() {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/ChangePasswordHostView.kt")
        assertTrue("the view source is not at ${file.absolutePath}", file.isFile)
        val text = file.readText()
        val start = text.indexOf("override fun done(lostResults: Int)")
        assertTrue("the view declares no done with the lost results", start >= 0)
        val end = text.indexOf("\n    }", start)
        assertTrue("the body of done with the lost results does not close", end >= 0)
        val body = text.substring(start, end)
        assertTrue("the boxes are not wiped: $body", body.contains("wipeBoxes()"))
        assertTrue("the handler is not told the number: $body", body.contains("handler.done(lostResults)"))
        assertTrue("the view does not redraw: $body", body.contains("show(drawn)"))
    }

    /** A handler that stands on the question; [told] records which answer runs. */
    private fun asking(lostResults: Int, told: MutableList<String> = mutableListOf()): ChangePasswordIntentHandler {
        val handler = ChangePasswordIntentHandler { _, _ -> }
        handler.busy()
        handler.ask(lostResults, { told += "anyway" }, { told += "leave" })
        return handler
    }

    /** The texts below the last box, a control marked with its id. */
    private fun bottomOf(state: ChangePasswordState): List<String> =
        changePasswordBottom(state).children.map { node ->
            when (node) {
                is Action -> "${node.id}=${node.text}"
                is Label -> node.text
                else -> node.id
            }
        }

    @Test
    fun `the question gives the number in digits, singular and plural`() {
        assertEquals("1 agent result cannot be saved and would be lost.", asking(1).current().line())
        assertEquals("4 agent results cannot be saved and would be lost.", asking(4).current().line())
        assertEquals("AskingLostResults", asking(4).current().toString())
    }

    @Test
    fun `the question shows its two controls in place of the submit control`() {
        assertEquals(
            listOf(
                "2 agent results cannot be saved and would be lost.",
                "changepassword.gap.button",
                "changepassword.anyway=Change the password anyway",
                "changepassword.gap.between",
                "changepassword.leave=Leave it",
            ),
            bottomOf(asking(2).current()),
        )
        assertEquals(
            listOf("changepassword.gap.button", "changepassword.submit=Change password"),
            bottomOf(ChangePasswordState.Idle),
        )
    }

    @Test
    fun `the question has a raised and an outlined control, as every question of the app`() {
        val looks = changePasswordBottom(asking(2).current()).children.filterIsInstance<Action>().map { it.id to it.kit }
        assertEquals(
            listOf(
                ChangePasswordNodeIds.ANYWAY to KitLook.RAISED,
                ChangePasswordNodeIds.LEAVE to KitLook.OUTLINED,
            ),
            looks,
        )
    }

    @Test
    fun `anyway runs that answer once and the screen is busy`() {
        val told = mutableListOf<String>()
        val handler = asking(2, told)
        assertEquals(ChangePasswordState.Busy, handler.anyway())
        handler.anyway()
        handler.leaveIt()
        assertEquals(listOf("anyway"), told)
    }

    @Test
    fun `leaving runs that answer once and says the password was not changed`() {
        val told = mutableListOf<String>()
        val handler = asking(2, told)
        assertEquals("Your password was not changed.", handler.leaveIt().line())
        handler.leaveIt()
        handler.anyway()
        assertEquals(listOf("leave"), told)
    }

    @Test
    fun `a redraw keeps the question and a later state drops its answers`() {
        val told = mutableListOf<String>()
        val handler = asking(2, told)
        assertEquals(ChangePasswordState.AskingLostResults(2), handler.refresh())
        handler.failed(null)
        handler.anyway()
        handler.leaveIt()
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `a control that cannot ask leaves it`() {
        val told = mutableListOf<String>()
        val control = object : ChangePasswordControl {
            override fun refresh() = Unit
            override fun busy() = Unit
            override fun held() = Unit
            override fun done() = Unit
            override fun wrongCurrent() = Unit
            override fun signInAgain() = Unit
            override fun failed(line: String?) = Unit
        }
        control.askLostResults(3, { told += "anyway" }, { told += "leave" })
        assertEquals(listOf("leave"), told)
    }

    @Test
    fun `a change not sent because another one runs shows that sentence as a failure`() {
        val lines = mutableListOf<String?>()
        val control = object : ChangePasswordControl {
            override fun refresh() = Unit
            override fun busy() = Unit
            override fun held() = Unit
            override fun done() = Unit
            override fun wrongCurrent() = Unit
            override fun signInAgain() = Unit
            override fun failed(line: String?) {
                lines += line
            }
        }
        control.anotherRunning()
        assertEquals(
            listOf<String?>("Another password change is still running. Wait a moment, then try again."),
            lines,
        )
    }

    @Test
    fun `the view draws the question, answers its controls and leaves it off the window`() {
        val text = File("src/main/kotlin/dev/breaker/dictation/ui/render/ChangePasswordHostView.kt").readText()
        assertTrue(text.contains("place(bottomHolder, changePasswordBottom(state))"))
        assertTrue(text.contains("ChangePasswordNodeIds.ANYWAY ->"))
        assertTrue(text.contains("drawn = handler.anyway()"))
        assertTrue(text.contains("ChangePasswordNodeIds.LEAVE ->"))
        assertTrue(text.contains("drawn = handler.ask(lostResults, anyway, leave)"))
        val detach = text.substring(text.indexOf("override fun onDetachedFromWindow()"))
        assertTrue("a view off the window keeps the question", detach.contains("handler.leaveIt()"))
    }
}
