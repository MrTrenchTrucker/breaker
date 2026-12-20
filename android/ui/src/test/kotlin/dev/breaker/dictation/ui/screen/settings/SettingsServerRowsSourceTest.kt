package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.gate.MAIN_SOURCES
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A server address control is drawn only when it can act, read from the real settings rows file. The rules read the
 * code of that file with comments and string literals blanked. Each rule runs first on samples made from the real
 * text with one change: a sample that breaks its rule must be reported, a harmless edit must not, and a sample whose
 * text is missing fails by name.
 */
class SettingsServerRowsSourceTest {
    private val fileName = "screen/settings/SettingsServerRows.kt"

    /** The controls of a row are drawn from the enabled ones only. */
    private val drawnWhenEnabled = Regex(
        """\bserverRowActions\s*\(\s*index\s*,\s*rowCount\s*,\s*storedCount\s*\)\s*\.\s*filter\s*\{\s*it\.enabled\s*\}""",
    )

    /** The one-address line is drawn only when exactly one address is stored. */
    private val oneAddressLineGated = Regex(
        """\bif\s*\(\s*storedAddressCount\s*\(\s*held\s*\)\s*==\s*1\s*\)\s*\{\s*add\s*\(\s*bodyLabel\s*\(\s*SettingsIds\.SERVER_KEEP_ONE_LINE\b""",
    )

    private class Rule(val name: String, val holds: (String) -> Boolean)

    /** An edit of the real file from [before] to [after]; the rule named [rule] is the one it must break. */
    private class Sample(val rule: String, val before: String, val after: String)

    private val rules: List<Rule> = listOf(
        Rule("ONLY_ENABLED_CONTROLS_ARE_DRAWN") { code -> drawnWhenEnabled.containsMatchIn(code) },
        Rule("ONE_ADDRESS_LINE_ONLY_WITH_ONE_STORED") { code -> oneAddressLineGated.containsMatchIn(code) },
    )

    private val firing: List<Sample> = listOf(
        Sample("ONLY_ENABLED_CONTROLS_ARE_DRAWN", ".filter { it.enabled }", ""),
        Sample("ONLY_ENABLED_CONTROLS_ARE_DRAWN", ".filter { it.enabled }", ".filter { !it.enabled }"),
        Sample("ONE_ADDRESS_LINE_ONLY_WITH_ONE_STORED", "if (storedAddressCount(held) == 1) {", "if (true) {"),
        Sample(
            "ONE_ADDRESS_LINE_ONLY_WITH_ONE_STORED",
            "if (storedAddressCount(held) == 1) {",
            "if (storedAddressCount(held) == 2) {",
        ),
    )

    /** Edits that change spacing or break a line and must leave every rule true. */
    private val quiet: List<Sample> = listOf(
        Sample("", ".filter { it.enabled }", ".filter {  it.enabled  }"),
        Sample("", "if (storedAddressCount(held) == 1) {", "if ( storedAddressCount( held ) == 1 ) {"),
        Sample("", "if (storedAddressCount(held) == 1) {", "if (storedAddressCount(held) ==\n            1) {"),
    )

    /** The real text of the file, read from the main tree; the test fails when the file is not there. */
    private fun realText(): String {
        val text = MAIN_SOURCES.toMap()[fileName]
        assertTrue("the settings rows file is missing from the main tree: $fileName", text != null)
        return text ?: ""
    }

    /** The real text with [sample] applied once; fails by name when the sample text is not in the file exactly once. */
    private fun withSample(sample: Sample): String {
        val text = realText()
        assertEquals("the sample text must be in the file exactly once: ${sample.before}", 2, text.split(sample.before).size)
        return text.replace(sample.before, sample.after)
    }

    private fun codeOf(text: String): String = withoutCommentsAndStrings(text)

    @Test
    fun `every rule holds on the real settings rows file`() {
        val code = codeOf(realText())
        for (rule in rules) assertTrue("${rule.name} does not hold on the real file", rule.holds(code))
    }

    @Test
    fun `each firing sample breaks the rule it names`() {
        for (sample in firing) {
            val code = codeOf(withSample(sample))
            val rule = rules.single { it.name == sample.rule }
            assertFalse("${sample.rule} did not fire on '${sample.after}'", rule.holds(code))
        }
    }

    @Test
    fun `spacing and a line break break no rule`() {
        for (sample in quiet) {
            val code = codeOf(withSample(sample))
            for (rule in rules) assertTrue("${rule.name} fired on the harmless edit '${sample.after}'", rule.holds(code))
        }
    }

    @Test
    fun `a sample whose text is missing fails by name`() {
        val missing = Sample("ONLY_ENABLED_CONTROLS_ARE_DRAWN", "no such text in the file", "x")
        val thrown = assertThrows(AssertionError::class.java) { withSample(missing) }
        assertTrue("the failure must name the lost text, got ${thrown.message}", thrown.message!!.contains("no such text in the file"))
    }
}
