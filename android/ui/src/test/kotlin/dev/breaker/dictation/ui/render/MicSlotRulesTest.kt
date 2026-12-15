package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The placement of the app's mic view in a slot of a rendered tree, checked as text: the mic leaves
 * its old parent before it is added to the new one, it takes the slot's id, the full width and the
 * slot height, it is centred, and it replaces the slot at the slot's index.
 */
class MicSlotRulesTest {

    private val source: String by lazy { mainSourceOf("render/MicSlot.kt") }

    private val leaveRule = "the mic is added before it leaves its old parent"
    private val tagRule = "the mic is not tagged with the slot id"
    private val widthRule = "the mic is not given the full width"
    private val heightRule = "the mic is not sized from the slot height"
    private val centreRule = "the mic is not centred in the slot"
    private val replaceRule = "the slot is not replaced at its index"

    private val spaces = Regex("""\s+""")

    /** The code of [text]: comments and string literals removed, and every run of whitespace a single space. */
    private fun codeOf(text: String): String = withoutCommentsAndStrings(text).replace(spaces, " ")

    /** The named problems with the placement in [text]; an empty list means every rule holds. */
    private fun micProblemsIn(text: String): List<String> {
        val code = codeOf(text)
        val leftParent = code.indexOf("(micView.parent as? ViewGroup)?.removeView(micView)")
        val added = code.indexOf("parent.addView(micView, index)")
        val removedSlot = code.indexOf("parent.removeViewAt(index)")
        return listOfNotNull(
            leaveRule.takeUnless { leftParent in 0 until added },
            tagRule.takeUnless { code.contains("micView.tag = id") },
            widthRule.takeUnless { code.contains("ViewGroup.LayoutParams.MATCH_PARENT,") },
            heightRule.takeUnless { code.contains("HomeGeometry.slotHeightDp(usableHeightDp)") },
            centreRule.takeUnless { code.contains("Gravity.CENTER_HORIZONTAL") },
            replaceRule.takeUnless { removedSlot in 0 until added },
        )
    }

    @Test
    fun `the mic leaves its old parent before it is added to the new one`() {
        assertTrue("the placement breaks: $leaveRule", micProblemsIn(source).none { it == leaveRule })
    }

    @Test
    fun `the mic takes the slot id, the full width, the slot height and the centre`() {
        val problems = micProblemsIn(source)
        for (rule in listOf(tagRule, widthRule, heightRule, centreRule)) {
            assertTrue("the placement breaks: $rule", problems.none { it == rule })
        }
    }

    @Test
    fun `the mic replaces the slot at the slot's index`() {
        assertTrue("the placement breaks: $replaceRule", micProblemsIn(source).none { it == replaceRule })
    }

    @Test
    fun `a placement with no removal from the old parent is refused`() {
        val marker = "(micView.parent as? ViewGroup)?.removeView(micView)"
        assertEquals("the removal is not in the source exactly once", 1, Regex(Regex.escape(marker)).findAll(source).count())
        val broken = source.replace(marker, "")
        val problems = micProblemsIn(broken)
        assertTrue("the removal rule did not fire: $problems", problems.contains(leaveRule))
    }

    @Test
    fun `the real placement passes every rule`() {
        assertEquals("problems in the real placement", emptyList<String>(), micProblemsIn(source))
    }
}
