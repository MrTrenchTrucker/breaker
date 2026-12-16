package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flow has no timer and no thread of its own: the phone checks a training job only when the screen opens, and every
 * other call is a worker the app hands in. Each word below is a use in code if it is named there; a word in a comment or
 * a string is not a use (AppSourceFiles blanks both before the rule reads the text). Each word has a broken sample that
 * the rule must refuse and the real source must pass.
 */
class TrainingFlowSourceRulesTest {

    private val forbidden: List<String> = listOf("Thread", "Handler", "Timer", "schedule", "sleep", "postDelayed")

    /** The rule for one word: the word as a whole identifier in the code of a file. */
    private fun names(word: String, code: String): Boolean = Regex("""\b${word}\b""").containsMatchIn(code)

    private fun flowCode(): String = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/TrainingFlow.kt")).code

    @Test
    fun `the real flow source names none of the timer and thread words`() {
        val code = flowCode()
        assertTrue("app: the flow source has no code to read", code.length > 1000)
        assertEquals("app: the word table has the wrong size", 6, forbidden.size)
        for (word in forbidden) {
            assertFalse("app: TrainingFlow.kt names $word, so the flow has a timer or a thread of its own", names(word, code))
        }
    }

    @Test
    fun `a broken sample naming each word is refused by the rule for that word`() {
        for (word in forbidden) {
            val sample = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/TrainingFlow.kt") + "\nfun go() {\n    $word()\n}\n").code
            assertTrue("app: the rule did not refuse a sample that names $word", names(word, sample))
        }
    }

    @Test
    fun `a word in a comment or in a string is not a use, so a quiet sample is accepted`() {
        val quiet = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/TrainingFlow.kt") + "\n" +
            "// Thread and Timer are not used here\n" +
                "fun go() {\n" +
                "    val label = \"sleep and schedule are words, not calls\"\n" +
                "    val cache = ThreadSafeCache()\n" +
                "    main.post { draw() }\n" +
                "}\n",
        ).code
        for (word in forbidden) {
            assertFalse("app: the rule refused a quiet sample for $word", names(word, quiet))
        }
    }
}
