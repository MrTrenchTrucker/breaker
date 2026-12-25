package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * How the app's sentence about a model that was not downloaded gets onto Settings, pinned as text, because no JVM test
 * can build a view. The view keeps no sentence itself: it asks at every drawing, so what it shows is what holds now.
 * Each rule holds on the real file and is shown to fire on an edited copy.
 */

private const val HOST = "render/SettingsHostView.kt"

private fun problemsOf(text: String): List<String> {
    val code = shaped(withoutCommentsAndStrings(text))
    val rows = pinBodyOf(code, "private fun modelRowsNow()")
    val taken = pinBodyOf(code, "override fun showModelRefusal(")
    val field = code.indexOf(shaped("private var modelRefusal: (String) -> String? = { null }"))
    return listOfNotNull(
        "a row does not ask for its own model".takeUnless { "refusal = modelRefusalLine(offered.id, installed, modelRefusal)" in rows },
        "the app's answer is not taken and drawn".takeUnless { "modelRefusal = sentence show(refreshed())" in taken },
        "the reader is not there at the first drawing".takeUnless { field in 0 until code.indexOf(" init {") },
    )
}

/** Settings asks the app why a model was not downloaded each time it draws the rows. */
class ModelRefusalRulesTest {
    private val real = mainSourceOf(HOST)

    private fun assertCaught(reason: String, old: String, new: String) {
        assertEquals("the text to change is not there exactly once: $old", 1, real.split(old).size - 1)
        val problems = problemsOf(real.replace(old, new))
        assertTrue("nothing fired, expected '$reason' in $problems", reason in problems)
    }

    @Test
    fun `the rows ask for the refusal of their own model at every drawing`() {
        assertEquals("the real host", emptyList<String>(), problemsOf(real))
        assertCaught("a row does not ask for its own model", "modelRefusalLine(offered.id, installed, modelRefusal)", "null")
        assertCaught("the app's answer is not taken and drawn", "modelRefusal = sentence\n        show(refreshed())", "modelRefusal = sentence")
        assertCaught("the reader is not there at the first drawing", "    private var modelRefusal: (String) -> String? = { null }\n", "")
    }
}
