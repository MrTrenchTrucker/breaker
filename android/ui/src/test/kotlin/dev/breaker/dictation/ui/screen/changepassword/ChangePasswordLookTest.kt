package dev.breaker.dictation.ui.screen.changepassword

import dev.breaker.dictation.ui.controls.ControlTexts
import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.BackArrow
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.titleBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The look of the change password screen: the title bar the other screens have, with its way back,
 * and one raised main button at a time. The nodes are checked as they are built. The view needs a
 * device, so its part is read as source text, and each text rule also runs on an edited copy that
 * it must report.
 */
class ChangePasswordLookTest {

    private val question = ChangePasswordState.AskingLostResults(2)

    /** Every state the screen can stand on, the question apart. */
    private val plainStates = listOf(
        ChangePasswordState.Idle,
        ChangePasswordState.Busy,
        ChangePasswordState.Mismatch,
        ChangePasswordState.Held,
        ChangePasswordState.Done,
        ChangePasswordState.DoneWithLostResults(2),
        ChangePasswordState.LeftUnchanged,
        ChangePasswordState.Failed("No answer."),
        ChangePasswordState.WrongCurrent,
        ChangePasswordState.SignInAgain,
    )

    private fun looksOf(state: ChangePasswordState): List<Triple<String, KitLook?, Emphasis>> =
        changePasswordBottom(state).children.filterIsInstance<Action>().map { Triple(it.id, it.kit, it.emphasis) }

    /** The ids below the last box, a gap with its size. */
    private fun rowsOf(nodes: List<Node>): List<String> =
        nodes.map { if (it is Spacer) "${it.id} ${it.size}" else it.id }

    @Test
    fun `the screen begins with the shared title bar and a gap under it`() {
        val bar = titleBar("changepassword", ChangePasswordTexts.TITLE)
        assertEquals(bar + listOf<Node>(Spacer("changepassword.gap.head", Space.L)), changePasswordHead())
    }

    @Test
    fun `the title bar holds the named back arrow and then the title`() {
        val bar = changePasswordHead().first() as Box
        assertEquals(listOf("changepassword.back", "changepassword.title"), bar.children.map { it.id })
        val arrow = bar.children.first() as BackArrow
        assertEquals(ScreenIntent.Back, arrow.intent)
        assertEquals(ControlTexts.BACK_ARROW, arrow.description)
    }

    @Test
    fun `the submit control is the one raised main button in every state but the question`() {
        for (state in plainStates) {
            assertEquals(
                "the controls in $state",
                listOf(Triple(ChangePasswordNodeIds.SUBMIT, KitLook.RAISED, Emphasis.PRIMARY)),
                looksOf(state),
            )
        }
    }

    @Test
    fun `the question has one raised main button and the way out is outlined`() {
        assertEquals(
            listOf(
                Triple(ChangePasswordNodeIds.ANYWAY, KitLook.RAISED, Emphasis.PRIMARY),
                Triple(ChangePasswordNodeIds.LEAVE, KitLook.OUTLINED, Emphasis.SECONDARY),
            ),
            looksOf(question),
        )
    }

    @Test
    fun `the gaps keep the boxes, the submit control and the line apart`() {
        assertEquals(
            listOf("changepassword.gap.button S", "changepassword.submit"),
            rowsOf(changePasswordBottom(ChangePasswordState.Idle).children),
        )
        assertEquals(
            listOf("changepassword.gap.button S", "changepassword.submit", "changepassword.gap.line S", "changepassword.line"),
            rowsOf(changePasswordBottom(ChangePasswordState.Done).children),
        )
    }

    @Test
    fun `the gaps keep the question and its two controls apart`() {
        assertEquals(
            listOf(
                "changepassword.line", "changepassword.gap.button S", "changepassword.anyway",
                "changepassword.gap.between S", "changepassword.leave",
            ),
            rowsOf(changePasswordBottom(question).children),
        )
    }

    /** [text] without comments, with every run of blanks as one space. */
    private fun codeOf(text: String): String = withoutComments(text).replace(Regex("""\s+"""), " ")

    /** The problems with the view's source [text]; none when it draws the head and takes the way back. */
    private fun viewProblems(text: String): List<String> {
        val code = codeOf(text)
        return listOfNotNull(
            "the head is not drawn".takeUnless { code.contains("place(titleHolder, changePasswordHead())") },
            "the way back is not the activity's own, or it does more than that".takeUnless {
                code.contains(
                    "private fun onIntent(intent: ScreenIntent) { if (intent == ScreenIntent.Back) { " +
                        "(context as? Activity)?.onBackPressed() return } " +
                        "when ((intent as? ScreenIntent.Setup)?.action) {",
                )
            },
            "the padding is not open for the full-width rule".takeUnless {
                code.contains("addView(column) openForBleed() show(drawn)")
            },
        )
    }

    /** [text] with [part] replaced by [other]; fails by name when [part] is not there exactly once. */
    private fun replaceOnce(text: String, part: String, other: String): String {
        assertEquals("not exactly once: $part", 1, text.split(part).size - 1)
        return text.replace(part, other)
    }

    @Test
    fun `the view draws the head and hands the back arrow to the activity in every state`() {
        assertEquals(emptyList<String>(), viewProblems(mainSourceOf(VIEW)))
    }

    @Test
    fun `a view that drops the head, the way back or the open padding is reported`() {
        val view = mainSourceOf(VIEW)
        val edits = listOf(
            Triple("place(titleHolder, changePasswordHead())", "", "the head is not drawn"),
            Triple("(context as? Activity)?.onBackPressed()", "// (context as? Activity)?.onBackPressed()", "the way back"),
            Triple("intent == ScreenIntent.Back", "intent == ScreenIntent.Back && drawn != ChangePasswordState.Busy", "the way back"),
            Triple("        openForBleed()\n", "", "the padding is not open"),
        )
        for ((part, other, problem) in edits) {
            val found = viewProblems(replaceOnce(view, part, other))
            assertTrue("$part must be reported with '$problem', got $found", found.any { it.startsWith(problem) })
        }
    }

    private companion object {
        const val VIEW = "render/ChangePasswordHostView.kt"
    }
}
