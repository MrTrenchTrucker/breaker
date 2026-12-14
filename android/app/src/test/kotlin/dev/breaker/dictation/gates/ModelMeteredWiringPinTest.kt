package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the two lines that make the mobile-data ask live, because no JVM test can run them: the
 * `ModelDownloader(` construction in `host/TileHost.kt` must pass the phone's own reading
 * (`metered = appMeteredNow(context)`), and that reading in `wiring/AndroidSwaps.kt` must count a
 * missing network reading as metered. Without the first line the downloader falls back to its own
 * default, and without the second a phone that cannot be asked downloads without asking.
 * It works like `HostGateNoticeTest`: the rules read the real files with comments and literal text
 * removed by the shared scanner, each rule holds on the real file, is broken by at least two edited
 * samples, and stays quiet on harmless edits; an edit whose target text is missing fails by name.
 */
internal class ModelMeteredWiringPinTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"
    private val files: Map<String, String> = mapOf(
        "host" to dir + "host/TileHost.kt",
        "swaps" to dir + "wiring/AndroidSwaps.kt",
    )

    private class Rule(val name: String, val file: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)
    private class Quiet(val file: String, val old: String, val new: String)

    /** The pattern must match the code exactly [times] times. */
    private fun rx(name: String, file: String, pattern: String, times: Int = 1) =
        Rule(name, file) { Regex(pattern).findAll(it).count() == times }

    private val wired: String = "metered = appMeteredNow(context),"
    private val swapped: String = "isActiveNetworkMetered ?: true"

    private val rules: List<Rule> = listOf(
        rx(
            "DOWNLOADER_GETS_THE_PHONES_METERED_READING", "host",
            """\bModelDownloader\s*\((?:(?!\bModelDownloader\b)[\s\S])*?""" +
                """\bmetered\s*=\s*appMeteredNow\s*\(\s*context\s*\)\s*,?\s*\)""",
        ),
        rx("THE_PHONES_METERED_READING_IS_BUILT_ONCE", "host", """\bappMeteredNow\s*\("""),
        rx("A_MISSING_NETWORK_READING_COUNTS_AS_METERED", "swaps", """\bisActiveNetworkMetered\s*\?:\s*true\b"""),
    )
    private val firing: List<Sample> = listOf(
        Sample("DOWNLOADER_GETS_THE_PHONES_METERED_READING", wired, "metered = { false },"),
        Sample("DOWNLOADER_GETS_THE_PHONES_METERED_READING", wired + "\n", ""),
        Sample("DOWNLOADER_GETS_THE_PHONES_METERED_READING", wired, "metered = appMeteredNow(other),"),
        Sample("THE_PHONES_METERED_READING_IS_BUILT_ONCE", wired, wired + "\n        extra = appMeteredNow(context),"),
        Sample("THE_PHONES_METERED_READING_IS_BUILT_ONCE", wired, "metered = { false },"),
        Sample("A_MISSING_NETWORK_READING_COUNTS_AS_METERED", swapped, "isActiveNetworkMetered ?: false"),
        Sample("A_MISSING_NETWORK_READING_COUNTS_AS_METERED", swapped, "isActiveNetworkMetered ?: !true"),
    )
    private val quiet: List<Quiet> = listOf(
        Quiet("host", wired, "metered = appMeteredNow( context ), // { false }"),
        Quiet("host", "main = main,", "main = main, /* appMeteredNow( */"),
        Quiet("swaps", swapped, "isActiveNetworkMetered ?: true // ?: false"),
    )

    private fun edit(text: String, old: String, new: String): String {
        val at = text.indexOf(old)
        check(at >= 0) { "app: a metered wiring sample lost its text '$old'" }
        return text.substring(0, at) + new + text.substring(at + old.length)
    }
    private fun raw(key: String): String = AppSourceFiles.mainFile(files.getValue(key))
    private fun codeOf(key: String, old: String? = null, new: String = ""): String =
        AppSourceFiles.strip(if (old == null) raw(key) else edit(raw(key), old, new)).code
    private fun fileOf(rule: String): String = rules.first { it.name == rule }.file

    @Test
    fun `every rule holds on the real files`() {
        for (key in files.keys) assertTrue("app: ${files.getValue(key)} was read as empty", codeOf(key).isNotBlank())
        for (rule in rules) assertTrue("app: ${files.getValue(rule.file)} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
    }

    @Test
    fun `the firing samples cover each rule at least twice`() {
        val names = rules.map { it.name }
        assertEquals("app: a metered wiring rule name is used twice", names.toSet().size, names.size)
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", names.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val count = firing.count { it.rule == rule.name }
            assertTrue("app: metered wiring rule ${rule.name} needs at least two firing samples, has $count", count >= 2)
        }
        for (key in files.keys) assertTrue("app: no harmless edit is listed for $key", quiet.any { it.file == key })
    }

    @Test
    fun `every rule fires on each of its edited samples`() {
        val byName = rules.associateBy { it.name }
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            val code = codeOf(fileOf(sample.rule), sample.old, sample.new)
            assertFalse("app: metered wiring rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(code))
        }
    }

    @Test
    fun `no rule fires on a harmless edit`() {
        for (sample in quiet) {
            for (rule in rules.filter { it.file == sample.file }) {
                val code = codeOf(sample.file, sample.old, sample.new)
                assertTrue("app: metered wiring rule ${rule.name} must stay quiet on the harmless edit '${sample.old}' => '${sample.new}'", rule.holds(code))
            }
        }
    }

    @Test
    fun `a sample whose target text is missing fails by name`() {
        val thrown = assertThrows("app: a missing target must fail", IllegalStateException::class.java) { edit("val a = 1", "no such text", "x") }
        assertTrue("app: the failure must name the lost text, got ${thrown.message}", thrown.message!!.contains("no such text"))
    }
}
