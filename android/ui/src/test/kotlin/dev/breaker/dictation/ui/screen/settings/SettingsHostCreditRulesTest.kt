package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import dev.breaker.dictation.ui.render.pinBodyOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The credit of an offered model on its way through the settings host, read as text because no JVM test can build
 * the view. The host makes each row as one copy of the offered model and sets only what it knows about the phone,
 * so the facts the app gives, the credit among them, reach the drawn row as they are.
 */
class SettingsHostCreditRulesTest {
    private val host = withoutComments(mainSourceOf("render/SettingsHostView.kt")).replace(Regex("""\s+"""), " ")

    /** What the app says about an offered model; the host hands on each of them and sets none. */
    private val appFacts = listOf("id", "label", "rating", "sizeMb", "credit")

    private fun problems(code: String): List<String> {
        val rows = pinBodyOf(code, "private fun modelRowsNow()")
        val oneCopy = Regex("""\bcopy\(""").findAll(rows).count() == 1 && "offered.copy(" in rows && "ModelRowItem(" !in rows
        return listOfNotNull(
            "the rows are not made from the offered models".takeUnless { "return offeredModels().map { offered ->" in rows },
            "a row is not one copy of its offered model".takeUnless { oneCopy },
            "the drawn row does not get these rows".takeUnless { "rows = modelRowsNow()" in code },
        ) + appFacts.filter { Regex("""\b$it\s*=(?!=)""").containsMatchIn(rows) }.map { "the host sets the app's fact $it" }
    }

    private fun edited(old: String, new: String): String {
        assertEquals("settings host: credit: the text to change is not there exactly once: $old", 1, Regex(Regex.escape(old)).findAll(host).count())
        return host.replace(old, new)
    }

    @Test
    fun `each settings row keeps the credit and every other fact of its offered model`() {
        assertEquals("settings host: credit", emptyList<String>(), problems(host))
    }

    @Test
    fun `a host that loses or changes a fact of the offered model is reported`() {
        val known = "inUse = offered.id == inUse,"
        val samples = mapOf(
            "a dropped credit" to (edited(known, "$known credit = null,") to "the host sets the app's fact credit"),
            "one credit for every model" to (edited(known, "$known credit = offeredModels().first().credit,") to "the host sets the app's fact credit"),
            "another label" to (edited(known, "$known label = offered.id,") to "the host sets the app's fact label"),
            "a row built anew" to (edited("offered.copy(", "ModelRowItem(") to "a row is not one copy of its offered model"),
            "a second copy" to (edited("offered.copy(", "offered.copy().copy(") to "a row is not one copy of its offered model"),
            "rows of nothing" to (edited("return offeredModels().map {", "return emptyList<ModelRowItem>().map {") to "the rows are not made from the offered models"),
            "rows that are not drawn" to (edited("rows = modelRowsNow()", "rows = emptyList()") to "the drawn row does not get these rows"),
        )
        for ((label, sample) in samples) {
            val found = problems(sample.first)
            assertTrue("settings host: credit: $label must be reported as '${sample.second}', got $found", sample.second in found)
        }
    }
}
