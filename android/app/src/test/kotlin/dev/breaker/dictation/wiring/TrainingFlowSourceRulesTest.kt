package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flow has no timer and no thread of its own: a check of a training job is queued through the app's delayed port
 * (TrainingPollClock), and every other call is a worker the app hands in. Each word below is a use in code if it is named there; a word in a comment or
 * a string is not a use (AppSourceFiles blanks both before the rule reads the text). Each word has a broken sample that
 * the rule must refuse and the real source must pass.
 */
class TrainingFlowSourceRulesTest {

    private val forbidden: List<String> = listOf("Thread", "Handler", "Timer", "schedule", "sleep")

    /** The files the glob must find: a floor, not the scope. */
    private val flowFiles: List<String> = listOf("wiring/TrainingFlow.kt", "wiring/TrainingFlowInstall.kt", "wiring/TrainingFlowDeletes.kt")

    /** The glob: every Training*.kt directly in wiring/; a file added later is read by itself. */
    private fun flowSources(): Map<String, String> = AppSourceFiles.mainKotlinSources().filterKeys { it.startsWith("wiring/Training") && it.endsWith(".kt") && !it.removePrefix("wiring/").contains('/') }

    /** The same word rule as before: one whole-identifier regex per forbidden word. */
    private val rules: Map<String, Regex> = forbidden.associateWith { Regex("\\b$it\\b") }

    @Test
    fun `the glob finds the three flow files and never fewer than three`() {
        val sources = flowSources()
        val missing = flowFiles.filter { it !in sources }
        assertTrue("app: the glob missed flow files: $missing", missing.isEmpty())
        assertTrue("app: the glob found only ${sources.size} Training files, expected at least 3", sources.size >= 3)
    }

    @Test
    fun `every Training file of the wiring names none of the timer and thread words`() {
        assertEquals("app: the word table has the wrong size", 5, forbidden.size)
        for ((name, text) in flowSources()) {
            assertTrue("app: $name has no code to read (a blank file must not pass)", AppSourceFiles.strip(text).code.length > 200)
        }
        val off = AppSourceFiles.offences(flowSources(), rules)
        assertEquals("app: a Training file of the wiring names a timer or thread word: $off", emptyList<String>(), off)
    }

    @Test
    fun `a word planted in each flow file is refused for that file and that word`() {
        for (file in flowFiles) {
            val real = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/" + file)
            for (word in forbidden) {
                val planted = real + "\nfun go() {\n    $word()\n}\n"
                assertEquals("app: the rule did not refuse $word planted in $file",
                    listOf("$file: $word x1"), AppSourceFiles.offences(mapOf(file to planted), rules))
            }
        }
    }

    @Test
    fun `a word in a comment or in a string is not a use, so a quiet sample is accepted`() {
        for (file in flowFiles) {
            val quiet = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/" + file) + "\n" +
            "// Thread and Timer are not used here\n" +
                "fun go() {\n" +
                "    val label = \"sleep and schedule are words, not calls\"\n" +
                "    val cache = ThreadSafeCache()\n" +
                "    main.post { draw() }\n" +
                "}\n"
            assertEquals("app: the rule refused a quiet sample for $file", emptyList<String>(), AppSourceFiles.offences(mapOf(file to quiet), rules))
        }
    }
}
