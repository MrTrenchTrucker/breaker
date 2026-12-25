package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The credit line of the model download page, pinned as text, because no JVM test can build the view.
 *
 * Under each model's button the page draws that model's credit, its name and maker, as a muted line and exactly as
 * given; a model with no credit, or a blank one, gets no line, and the page with one button names no credit. The rule
 * reads the code of the real file, with comments and string literals removed, and is shown to fire on edited copies of
 * it. Each edit first proves that the text it changes is there exactly once, so a copy cannot pass by changing nothing.
 */

private const val CREDIT_PAGE_SOURCE = "render/FirstRunDownloadPage.kt"

/** The start of the loop that draws one button for each model that is not on the phone. */
private const val MODEL_LOOP = "toDownload.forEachIndexed"

/** The line that puts a model's button on the page. */
private const val BUTTON_DRAWN = "page.addView(button)"

/** The line that puts a model's credit on the page, as given and muted. */
private const val CREDIT_DRAWN = "page.addView(mutedText(model.credit))"

/** The question that holds the credit line back for a model with nothing to credit. */
private const val CREDIT_GUARD = "if (!model.credit.isNullOrBlank()) "

/** The problems with the credit line in the page source [text]. */
private fun creditProblemsIn(text: String): List<String> {
    val code = shaped(withoutCommentsAndStrings(text))
    val loop = pinBodyOf(code, MODEL_LOOP)
    val problems = mutableListOf<String>()
    if (!loop.contains(CREDIT_DRAWN)) problems.add("the credit is not drawn as given under a model's button")
    if (!loop.contains(CREDIT_GUARD + CREDIT_DRAWN)) problems.add("the credit line is not held back when the credit is blank")
    val drawnAt = loop.indexOf(CREDIT_DRAWN)
    if (drawnAt >= 0 && drawnAt < loop.indexOf(BUTTON_DRAWN)) problems.add("the credit does not stand under its button")
    if (code.replace(loop, "").contains("credit")) problems.add("a credit is named outside the loop over the models")
    return problems
}

/** [text] with its one occurrence of [old] replaced by [new]; fails unless [old] is present exactly once. */
private fun editOnce(text: String, old: String, new: String): String {
    assertEquals("the text to change is not present exactly once: $old", 1, text.split(old).size - 1)
    return text.replace(old, new)
}

/** Asserts that one of [problems] names [reason], so the edited copy is shown to fire. */
private fun assertFires(what: String, problems: List<String>, reason: String) {
    assertTrue("$what: nothing fired, expected '$reason' in $problems", problems.any { it.contains(reason) })
}

/** The credit line of the model download page: the rule on the real file, and edited copies that must fail. */
class FirstRunCreditRulesTest {
    private val page: String = mainSourceOf(CREDIT_PAGE_SOURCE)

    @Test
    fun `each model's credit stands under its button as given`() {
        assertEquals("the real download page", emptyList<String>(), creditProblemsIn(page))
    }

    @Test
    fun `a page that loses, changes or unguards the credit line is caught`() {
        assertFires("the line removed", creditProblemsIn(editOnce(page, CREDIT_GUARD + CREDIT_DRAWN, "")), "not drawn as given")
        assertFires("the line only in a comment", creditProblemsIn(editOnce(page, CREDIT_GUARD, "// $CREDIT_GUARD")), "not drawn as given")
        assertFires("a trimmed credit", creditProblemsIn(editOnce(page, "mutedText(model.credit)", "mutedText(model.credit.trim())")), "not drawn as given")
        assertFires("the guard removed", creditProblemsIn(editOnce(page, CREDIT_GUARD, "")), "not held back")
        assertFires("a guard for null only", creditProblemsIn(editOnce(page, CREDIT_GUARD, "if (model.credit != null) ")), "not held back")
    }

    @Test
    fun `a credit above its button or outside the loop is caught`() {
        val lines = page.lines()
        val button = lines.indices.single { lines[it].trim() == BUTTON_DRAWN && lines[it + 1].trim() == CREDIT_GUARD + CREDIT_DRAWN }
        val swapped = lines.toMutableList().apply { add(button, removeAt(button + 1)) }.joinToString("\n")
        assertFires("the credit above the button", creditProblemsIn(swapped), "does not stand under its button")
        val one = "val button = fullButton(FirstRunWords.modelButton(), onDownload)"
        assertFires("a credit for the one button", creditProblemsIn(editOnce(page, one, "$one\npage.addView(mutedText(shown.credit))")), "outside the loop")
    }
}
