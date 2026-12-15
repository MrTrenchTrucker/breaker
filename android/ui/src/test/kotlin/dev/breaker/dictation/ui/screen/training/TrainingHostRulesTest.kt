package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The host view of the training pages, checked as text: the order of a redraw, the mic slot, the
 * path a setup tap takes to the app, Back, the absence of threads, the callback and the mode report.
 * Each rule is read from the real file. The broken samples are copies of the real file with one
 * statement changed, and the same rule must name the change.
 */
class TrainingHostRulesTest {

    private val host: String by lazy { mainSourceOf("screen/training/TrainingHostView.kt") }

    private val removalRule = "the host removes no child before it adds one"
    private val micRule = "the mic slot is placed outside the record page"
    private val acceptRule = "a setup tap is passed on before the page rules accept it"
    private val backRule = "Back does not reach the activity's back press"
    private val threadRule = "the host uses a thread, a handler, posted work, an executor or a lock"
    private val callbackRule = "the host has no callback until bind stores one"
    private val bindRule = "bind does not store the callback it is given"
    private val callRule = "the callback is called from more than one place"
    private val modeRule = "the mode is not reported exactly once"
    private val askRule = "the accept check does not ask the page rules"

    private val spaces = Regex("""\s+""")
    private val threading = Regex("""\b(?:Thread|Handler|Executor)\b|\bpost[A-Za-z]*\(|\bsynchronized\b""")

    /** The code of [text]: comments and string literals removed, and every run of whitespace a single space. */
    private fun codeOf(text: String): String = withoutCommentsAndStrings(text).replace(spaces, " ")

    private fun occurrences(text: String, part: String): Int = Regex(Regex.escape(part)).findAll(text).count()

    /** [text] with [old] replaced by [replacement]; fails by name when [old] is not exactly once in [text]. */
    private fun replaceOnce(text: String, old: String, replacement: String): String {
        assertEquals("the text to change is not exactly once: $old", 1, occurrences(text, old))
        return text.replace(old, replacement)
    }

    /** The named problems with the host in [text]; an empty list means every rule holds. */
    private fun hostProblemsIn(text: String): List<String> {
        val code = codeOf(text)
        return listOfNotNull(
            removalRule.takeUnless { code.indexOf("removeAllViews()") in 0 until code.indexOf("addView(") },
            micRule.takeUnless {
                code.contains("if (page == Page.RECORD) { placeMicSlot(") && occurrences(code, "placeMicSlot(") == 1
            },
            acceptRule.takeUnless { code.contains("if (accepts(intent.action)) onAction(intent.action)") },
            backRule.takeUnless {
                code.contains("if (intent == ScreenIntent.Back) {") && code.contains("(context as? Activity)?.onBackPressed()")
            },
            threadRule.takeIf { threading.containsMatchIn(code) },
            callbackRule.takeUnless { code.contains("private var onAction: (String) -> Unit = {}") },
            bindRule.takeUnless { code.contains("override fun bind(onAction: (String) -> Unit) { this.onAction = onAction }") },
            callRule.takeUnless { occurrences(code, "onAction(") == 1 },
            modeRule.takeUnless { occurrences(code, "onShownMode(") == 1 },
            askRule.takeUnless {
                code.contains("TrainingIntentRules.acceptsRecord(action, it)") &&
                    code.contains("TrainingIntentRules.acceptsTrain(action, it)")
            },
        )
    }

    @Test
    fun `the real host removes the child it drew before it adds the new one`() {
        assertTrue("the host breaks: $removalRule", hostProblemsIn(host).none { it == removalRule })
    }

    @Test
    fun `the record page alone places the mic slot`() {
        assertTrue("the host breaks: $micRule", hostProblemsIn(host).none { it == micRule })
    }

    @Test
    fun `a setup tap is passed on only after the page rules accept it`() {
        assertTrue("the host breaks: $acceptRule", hostProblemsIn(host).none { it == acceptRule })
        assertTrue("the host breaks: $askRule", hostProblemsIn(host).none { it == askRule })
    }

    @Test
    fun `Back goes to the activity's back press`() {
        assertTrue("the host breaks: $backRule", hostProblemsIn(host).none { it == backRule })
    }

    @Test
    fun `the host has no thread, handler, posted work, executor or lock`() {
        assertTrue("the host breaks: $threadRule", hostProblemsIn(host).none { it == threadRule })
    }

    @Test
    fun `the host starts with no callback and takes one only through bind`() {
        assertTrue("the host breaks: $callbackRule", hostProblemsIn(host).none { it == callbackRule })
        assertTrue("the host breaks: $bindRule", hostProblemsIn(host).none { it == bindRule })
    }

    @Test
    fun `the callback is reached from one place and the mode is reported once`() {
        assertTrue("the host breaks: $callRule", hostProblemsIn(host).none { it == callRule })
        assertTrue("the host breaks: $modeRule", hostProblemsIn(host).none { it == modeRule })
    }

    @Test
    fun `a host that never removes the drawn child before adding the new one is refused`() {
        val reordered = replaceOnce(host, "removeAllViews()", "")
        assertTrue("the removal rule did not fire: ${hostProblemsIn(reordered)}", hostProblemsIn(reordered).contains(removalRule))
    }

    @Test
    fun `a host that forwards a setup tap before the page rules accept it is refused`() {
        val forwarded = replaceOnce(host, "if (accepts(intent.action)) onAction(intent.action)", "onAction(intent.action)")
        assertTrue("the accept rule did not fire: ${hostProblemsIn(forwarded)}", hostProblemsIn(forwarded).contains(acceptRule))
    }

    @Test
    fun `the real host passes every rule`() {
        assertEquals("problems in the real host", emptyList<String>(), hostProblemsIn(host))
    }
}
