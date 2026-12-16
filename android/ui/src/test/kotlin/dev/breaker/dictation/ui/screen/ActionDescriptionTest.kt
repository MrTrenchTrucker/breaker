package dev.breaker.dictation.ui.screen

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The optional description of an action: it defaults to none, and both views that draw an action
 * read it and set it as the words a screen reader says, as the back arrow already does.
 */
class ActionDescriptionTest {

    private val renderer = "render/ScreenRenderer.kt"

    /**
     * The body of the function [name] in [code] (comment- and string-stripped): the text between the
     * first brace after its signature and the brace that closes it. Empty when the function is not there.
     */
    private fun bodyOf(code: String, name: String): String {
        val start = code.indexOf("fun $name(")
        if (start < 0) return ""
        val open = code.indexOf('{', start)
        if (open < 0) return ""
        var depth = 0
        var i = open
        while (i < code.length) {
            val c = code[i]
            if (c == '{') depth++ else if (c == '}') {
                depth--
                if (depth == 0) break
            }
            i++
        }
        return code.substring(open + 1, minOf(i, code.length))
    }

    /** True when [body] reads the node's description and assigns it to a content description. */
    private fun readsAndSetsDescription(body: String): Boolean =
        body.contains("node.description") && Regex("""\bcontentDescription\s*=""").containsMatchIn(body)

    @Test
    fun anActionHasNoDescriptionUnlessOneIsGiven() {
        assertNull(Action("a.id", "text", intent = ScreenIntent.Back).description)
        assertEquals("words", Action("a.id", "text", intent = ScreenIntent.Back, description = "words").description)
    }

    @Test
    fun theRendererReadsTheDescriptionOfAnActionInBothActionViewsAndTheBackArrow() {
        val code = withoutCommentsAndStrings(mainSourceOf(renderer))
        for (name in listOf("actionOf", "kitActionOf")) {
            val body = bodyOf(code, name)
            assertTrue("$name was not found in $renderer", body.isNotEmpty())
            assertTrue("$name does not read node.description into contentDescription", readsAndSetsDescription(body))
        }
        val arrow = bodyOf(code, "backArrowOf")
        assertTrue("backArrowOf was not found in $renderer", arrow.isNotEmpty())
        assertTrue("backArrowOf no longer reads node.description", arrow.contains("node.description"))
    }

    @Test
    fun theCheckRefusesAViewThatDoesNotReadTheDescriptionAndAcceptsOneThatDoes() {
        val withoutIt = "private fun actionOf(node: Action, theme: Theme): View =\n" +
            "    Button(context).apply {\n        text = node.text\n        setOnClickListener { }\n    }"
        assertFalse(readsAndSetsDescription(bodyOf(withoutCommentsAndStrings(withoutIt), "actionOf")))
        val readOnly = "private fun kitActionOf(kit: KitLook, node: Action): View {\n" +
            "    val words = node.description\n    return view\n}"
        assertFalse(readsAndSetsDescription(bodyOf(withoutCommentsAndStrings(readOnly), "kitActionOf")))
        val withIt = "private fun kitActionOf(kit: KitLook, node: Action): View {\n" +
            "    node.description?.let { view.contentDescription = it }\n    return view\n}"
        assertTrue(readsAndSetsDescription(bodyOf(withoutCommentsAndStrings(withIt), "kitActionOf")))
    }

    @Test
    fun theRendererReadsTheDescriptionOfALabel() {
        val code = withoutCommentsAndStrings(mainSourceOf(renderer))
        val body = bodyOf(code, "labelOf")
        assertTrue("labelOf was not found in $renderer", body.isNotEmpty())
        assertTrue("labelOf does not read node.description into contentDescription", readsAndSetsDescription(body))
    }

    @Test
    fun aLabelHasNoDescriptionUnlessOneIsGiven() {
        assertNull(Label("a.id", "text", TypeRole.BODY, PaletteSlot.TEXT).description)
        assertEquals("words", Label("a.id", "text", TypeRole.BODY, PaletteSlot.TEXT, description = "words").description)
    }
}
