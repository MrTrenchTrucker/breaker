package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The text with one link in it. Which characters the link covers is a plain function and is run here. The view
 * needs the platform, so how it is drawn is read from the source, and each rule is shown to fire on an edited copy.
 */
class LinkedTextRulesTest {
    private val view = mainSourceOf("render/LinkedTextView.kt")
    private val renderer = mainSourceOf("render/ScreenRenderer.kt")

    private val sentence = "Made by a driver."

    /** Each rule of the view: what it asks for, the code that meets it, and an edit of that code that breaks it. */
    private class Rule(val problem: String, val code: String, val broken: String)

    private val viewRules = listOf(
        Rule("the text is not in the body appearance", "setTextAppearance(appearanceOf(TypeRole.BODY))", "setTextAppearance(appearanceOf(TypeRole.MONO))"),
        Rule("the text is not in the body face", "typeface = typefaceOf(TypeRole.BODY, theme)", "typeface = typefaceOf(TypeRole.MONO, theme)"),
        Rule("the text is not in the colour of its node", "setTextColor(theme.color(node.color).argb)", "setTextColor(theme.color(PaletteSlot.TEXT).argb)"),
        Rule("the range of the node is not checked", "val range = linkRange(node.text, node.linkStart, node.linkLength)", "val range = 0 until 1"),
        Rule("a bad range does not draw the plain text", "if (range == null) { text = node.text } else {", "if (range == null) { visibility = View.GONE } else {"),
        Rule("the link is not in the accent colour", "LinkSpan(theme.color(PaletteSlot.ACCENT).argb)", "LinkSpan(theme.color(node.color).argb)"),
        Rule("a tap on the link does not report the intent of the node", ".argb) { onIntent(node.intent) }", ".argb) { }"),
        Rule("the link does not cover its own range", "setSpan(link, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)", "setSpan(link, 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)"),
        Rule("the view does not pass a tap to the link", "movementMethod = LinkMovementMethod.getInstance()", "movementMethod = null"),
        Rule("the touched link keeps a colour of the platform", "highlightColor = theme.color(PaletteSlot.SURFACE).argb", ""),
        Rule("the click of a screen reader is not given to the link", "setAccessibilityDelegate(LinkClick { onIntent(node.intent) })", ""),
        Rule("the link is not a clickable span", "private val report: () -> Unit) : ClickableSpan() {", "private val report: () -> Unit) : UnderlineSpan() {"),
        Rule("the link does not call its report on a tap", "override fun onClick(widget: View) = report()", "override fun onClick(widget: View) = Unit"),
        Rule("the link is not painted in its colour", "paint.color = colour", "paint.color = paint.linkColor"),
        Rule("the link is not underlined", "paint.isUnderlineText = true", "paint.isUnderlineText = false"),
        Rule(
            "another action than the click does not stay with the view",
            "if (action != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(host, action, args)",
            "",
        ),
        Rule("the click of a screen reader reports nothing", "super.performAccessibilityAction(host, action, args) report() return true", "super.performAccessibilityAction(host, action, args) return true"),
    )

    private val dispatchRule = Rule(
        "a linked text is not drawn by its own view over the full width",
        "is LinkedText -> linkedTextView(context, node, theme, onIntent).apply { layoutParams = rowParams() }",
        "is LinkedText -> View(context)",
    )

    /** The code of [text]: comments and string literals taken out, and every run of white space made one space. */
    private fun codeOf(text: String): String = withoutCommentsAndStrings(text).replace(Regex("\\s+"), " ")

    /** The rules of [rules] that [code] does not meet, by their problem. */
    private fun problemsIn(code: String, rules: List<Rule>): List<String> =
        rules.filterNot { it.code in code }.map { it.problem }

    /** Checks that the real [code] meets every rule, and that the edit of each rule is reported by that rule. */
    private fun assertRulesHoldAndFire(code: String, rules: List<Rule>) {
        assertEquals("the real source", emptyList<String>(), problemsIn(code, rules))
        for (rule in rules) {
            assertEquals("the code of a rule is not in the source exactly once: ${rule.code}", 2, code.split(rule.code).size)
            assertTrue("not reported: ${rule.problem}", rule.problem in problemsIn(code.replace(rule.code, rule.broken), rules))
        }
    }

    @Test
    fun `a good range covers exactly the characters of the link`() {
        assertEquals("a word inside the text", "driver", sentence.substring(linkRange(sentence, 10, 6)!!))
        assertEquals("a word at the start", "Made", sentence.substring(linkRange(sentence, 0, 4)!!))
        assertEquals("a run up to the last character", "driver.", sentence.substring(linkRange(sentence, 10, 7)!!))
        assertEquals("the whole text", sentence, sentence.substring(linkRange(sentence, 0, sentence.length)!!))
    }

    @Test
    fun `a range that starts before the text gives no link`() {
        assertNull(linkRange(sentence, -1, 4))
    }

    @Test
    fun `a range without a character gives no link`() {
        assertNull("no length", linkRange(sentence, 10, 0))
        assertNull("a length below zero", linkRange(sentence, 10, -1))
    }

    @Test
    fun `a range that ends past the text gives no link`() {
        assertNull("one character too long", linkRange(sentence, 10, 8))
        assertNull("a start past the end", linkRange(sentence, sentence.length, 1))
        assertNull("a length no text has", linkRange(sentence, 1, Int.MAX_VALUE))
        assertNull("an empty text", linkRange("", 0, 1))
    }

    @Test
    fun `a linked text keeps its fields in the order they are given and is a leaf`() {
        val node = LinkedText("intro", sentence, PaletteSlot.TEXT, 10, 6, ScreenIntent.Back)

        assertEquals("the start of the link", 10, node.linkStart)
        assertEquals("the length of the link", 6, node.linkLength)
        assertEquals("the colour of the text", PaletteSlot.TEXT, node.color)
        assertEquals("the intent of the link", ScreenIntent.Back, node.intent)
        assertEquals("a leaf", listOf("intro"), node.flatten().map { it.id })
    }

    @Test
    fun `the view draws the link and gives a tap and a screen reader the same intent`() {
        assertRulesHoldAndFire(codeOf(view), viewRules)
    }

    @Test
    fun `the renderer draws a linked text through that view`() {
        assertRulesHoldAndFire(codeOf(renderer), listOf(dispatchRule))
    }

    @Test
    fun `a rule that is only met in a comment is reported`() {
        val commented = view.replace("            movementMethod =", "            // movementMethod =")
        assertTrue("the edit did not change the source", commented != view)
        assertEquals(listOf("the view does not pass a tap to the link"), problemsIn(codeOf(commented), viewRules))
    }
}
