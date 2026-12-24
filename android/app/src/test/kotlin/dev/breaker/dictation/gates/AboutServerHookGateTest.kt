package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the server lines' hook in `InfoScreensWiring`: they are opened once when About opens and released when
 * the screen closes. The real file is read with comments and literal text removed by the shared scanner.
 */
internal class AboutServerHookGateTest {

    private val path: String = "kotlin/dev/breaker/dictation/wiring/InfoScreensWiring.kt"

    private val opened: Regex = Regex("""\baboutServerRows\s*=\s*aboutServer\s*\(\s*control\s*\)\s*\.\s*also\s*\{\s*it\s*\.\s*open\s*\(\s*\)\s*\}""")
    private val released: Regex = Regex("""\bfun\s+closeInfo\s*\(\s*\)\s*\{[^}]*\baboutServerRows\s*\?\s*\.\s*release\s*\(\s*\)""")

    private class Rule(val name: String, val holds: (String) -> Boolean)

    private fun rules(): List<Rule> = listOf(
        Rule("ABOUT_SERVER_LINES_ARE_OPENED") { opened.findAll(it).count() == 1 },
        Rule("ABOUT_SERVER_LINES_ARE_RELEASED_ON_CLOSE") { released.containsMatchIn(it) },
    )

    private fun problems(code: String): List<String> = rules().filterNot { it.holds(code) }.map { it.name }

    private fun realCode(): String = AppSourceFiles.strip(AppSourceFiles.mainFile(path)).code

    @Test
    fun `the real hook opens the server lines and releases them`() {
        assertEquals("app: the About server hook breaks a rule", emptyList<String>(), problems(realCode()))
    }

    @Test
    fun `each broken form of the hook breaks its rule`() {
        val real = realCode()
        val broken = listOf(
            Triple(".also { it.open() }", "", "ABOUT_SERVER_LINES_ARE_OPENED"),
            Triple("aboutServerRows?.release()", "", "ABOUT_SERVER_LINES_ARE_RELEASED_ON_CLOSE"),
        )
        for ((from, to, rule) in broken) {
            assertTrue("app: the planted edit of \"$from\" did not change the file", real.contains(from))
            assertEquals(listOf(rule), problems(real.replace(from, to)))
        }
    }
}
