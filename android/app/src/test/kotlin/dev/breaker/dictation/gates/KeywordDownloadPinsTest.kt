package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the lines that keep the automatic keyword download off mobile data and off when Voice control is off:
 * the keyword downloader never keeps a refusal as a yes, its fetch stops when the network turns metered, the tile
 * host hands the host the Voice control reading, and the host's start goes through that switch. Android code that
 * no JVM test can run, so the rules read the real files with comments and literal text removed by the shared
 * scanner, like `KeywordDownloadWiringGateTest`: each rule holds on the real file, is broken by at least two edited
 * samples and stays quiet on a harmless edit.
 */
internal class KeywordDownloadPinsTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"
    private val files: Map<String, String> = mapOf(
        "kd" to dir + "wiring/KeywordDownload.kt",
        "kh" to dir + "host/KeywordHost.kt",
        "th" to dir + "host/TileHost.kt",
        "ms" to dir + "wiring/ModelSupport.kt",
    )

    private class Rule(val name: String, val file: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)
    private class Quiet(val file: String, val old: String, val new: String)

    private fun rx(name: String, file: String, pattern: String, times: Int = 1) =
        Rule(name, file) { Regex(pattern).findAll(it).count() == times }

    private val setLine: String = "if (askOnMetered) asked.set(token.id)"
    private val hostLine: String = "main, root.serverUrl) { root.settingsStore.load().wakeListening }"
    private val startLine: String = "whenVoiceControlOn(voiceControl) { auto.maybeStart() }"
    private val fetcherLine: String = "HttpModelFetcher(sources.endpoint, cancelled = cancelOnMetered(metered))"

    private val rules: List<Rule> = listOf(
        rx("THE_KEYWORD_DOWNLOADER_NEVER_ASKS", "kd", """\baskOnMetered\s*=\s*false\b"""),
        rx("THE_KEYWORD_FETCH_STOPS_ON_MOBILE_DATA", "kd", """\bHttpModelFetcher\s*\(\s*sources\s*\.\s*endpoint\s*,\s*cancelled\s*=\s*cancelOnMetered\s*\(\s*metered\s*\)\s*\)"""),
        rx("THE_TILE_HOST_GIVES_THE_HOST_THE_SWITCH", "th", """\bKeywordHost\s*\(\s*context\s*,\s*root\s*\.\s*modelStore\s*,\s*modelBackground\s*,\s*main\s*,\s*root\s*\.\s*serverUrl\s*\)\s*\{\s*root\s*\.\s*settingsStore\s*\.\s*load\s*\(\s*\)\s*\.\s*wakeListening\s*\}"""),
        rx("THE_HOST_START_GOES_THROUGH_THE_SWITCH", "kh", """\bfun\s+maybeStart\s*\(\s*\)\s*\{\s*whenVoiceControlOn\s*\(\s*voiceControl\s*\)\s*\{\s*auto\s*\.\s*maybeStart\s*\(\s*\)\s*\}\s*\}"""),
        rx("THE_YES_IS_KEPT_ONLY_WHEN_ASKING", "ms", """\bif\s*\(\s*askOnMetered\s*\)\s*asked\s*\.\s*set\s*\(\s*token\s*\.\s*id\s*\)"""),
        rx("EVERY_WRITE_OF_THE_YES_IS_GUARDED", "ms", """\basked\s*\.\s*set\s*\(\s*token\s*\.\s*id\s*\)"""),
        rx("A_NEVER_ASKING_DOWNLOADER_SKIPS_THE_YES_CHECK", "ms", """\(\s*!\s*askOnMetered\s*\|\|\s*!\s*token\s*\.\s*yes\s*\)"""),
        rx("THE_YES_COMES_ONLY_FROM_THE_ASK_THAT_STANDS", "ms", """\bval\s+yes\s*=\s*asked\s*\.\s*getAndSet\s*\(\s*null\s*\)\s*==\s*wanted\s*&&\s*\(\s*sources\s*==\s*null\s*\|\|\s*sources\s*\.\s*refusalFor\s*\(\s*wanted\s*\)\s*!=\s*null\s*\)\s*val\s+token\s*=\s*Download\s*\(\s*wanted\s*,\s*yes\s*\)(?![\s\S]*\bDownload\s*\()"""),
    )
    private val firing: List<Sample> = listOf(
        Sample("THE_KEYWORD_DOWNLOADER_NEVER_ASKS", "    askOnMetered = false,\n", ""),
        Sample("THE_KEYWORD_DOWNLOADER_NEVER_ASKS", "askOnMetered = false,", "askOnMetered = true,"),
        Sample("THE_KEYWORD_FETCH_STOPS_ON_MOBILE_DATA", fetcherLine, "HttpModelFetcher(sources.endpoint, cancelled = { false })"),
        Sample("THE_KEYWORD_FETCH_STOPS_ON_MOBILE_DATA", fetcherLine, "HttpModelFetcher(sources.endpoint)"),
        Sample("THE_TILE_HOST_GIVES_THE_HOST_THE_SWITCH", hostLine, "main, root.serverUrl) { true }"),
        Sample("THE_TILE_HOST_GIVES_THE_HOST_THE_SWITCH", " { root.settingsStore.load().wakeListening }\n    private val modelDeletion", "\n    private val modelDeletion"),
        Sample("THE_HOST_START_GOES_THROUGH_THE_SWITCH", startLine, "auto.maybeStart()"),
        Sample("THE_HOST_START_GOES_THROUGH_THE_SWITCH", startLine, "whenVoiceControlOn({ true }) { auto.maybeStart() }"),
        Sample("THE_YES_IS_KEPT_ONLY_WHEN_ASKING", setLine, "asked.set(token.id)"),
        Sample("THE_YES_IS_KEPT_ONLY_WHEN_ASKING", setLine, "if (!askOnMetered) asked.set(token.id)"),
        Sample("EVERY_WRITE_OF_THE_YES_IS_GUARDED", setLine, "$setLine\n            asked.set(token.id)"),
        Sample("EVERY_WRITE_OF_THE_YES_IS_GUARDED", setLine, ""),
        Sample("A_NEVER_ASKING_DOWNLOADER_SKIPS_THE_YES_CHECK", "(!askOnMetered || !token.yes", "(!token.yes"),
        Sample("A_NEVER_ASKING_DOWNLOADER_SKIPS_THE_YES_CHECK", "(!askOnMetered || ", "(askOnMetered || "),
        Sample("THE_YES_COMES_ONLY_FROM_THE_ASK_THAT_STANDS", "asked.getAndSet(null) == wanted", "asked.get() == wanted"),
        Sample("THE_YES_COMES_ONLY_FROM_THE_ASK_THAT_STANDS", " && (sources == null || sources.refusalFor(wanted) != null)", ""),
        Sample("THE_YES_COMES_ONLY_FROM_THE_ASK_THAT_STANDS", "Download(wanted, yes)", "Download(wanted, true)"),
        Sample("THE_YES_COMES_ONLY_FROM_THE_ASK_THAT_STANDS", "        active.set(token)\n", "        active.set(Download(wanted, true))\n"),
    )
    private val quiet: List<Quiet> = listOf(
        Quiet("kd", "/** The stop signal of the keyword fetch", "/** askOnMetered = false HttpModelFetcher(cancelled = { false }) The stop signal of the keyword fetch"),
        Quiet("kh", "/** Downloads the keyword model when it is missing", "/** whenVoiceControlOn(voiceControl) KeywordHost( Downloads the keyword model when it is missing"),
        Quiet("th", "/** Shows the tile when the service goes on, hides it", "/** KeywordHost(context, root.modelStore, modelBackground, main) { true } Shows the tile when the service goes on, hides it"),
        Quiet("ms", "// false: a metered reading only refuses and never keeps a yes", "// asked.set(token.id) (!askOnMetered || asked.getAndSet(null) != token.id)"),
    )

    private fun edit(text: String, old: String, new: String): String {
        val at = text.indexOf(old)
        check(at >= 0) { "app: a keyword pin sample lost its text '$old'" }
        return text.substring(0, at) + new + text.substring(at + old.length)
    }
    private fun raw(key: String): String = AppSourceFiles.mainFile(files.getValue(key))
    private fun codeOf(key: String, old: String? = null, new: String = ""): String =
        AppSourceFiles.strip(if (old == null) raw(key) else edit(raw(key), old, new)).code

    @Test
    fun `every rule holds on the real files`() {
        for (key in files.keys) assertTrue("app: ${files.getValue(key)} was read as empty", codeOf(key).isNotBlank())
        for (rule in rules) assertTrue("app: ${files.getValue(rule.file)} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
    }

    @Test
    fun `the firing samples cover each rule at least twice`() {
        val names = rules.map { it.name }
        assertEquals("app: a keyword pin rule name is used twice", names.toSet().size, names.size)
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", names.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val count = firing.count { it.rule == rule.name }
            assertTrue("app: keyword pin rule ${rule.name} needs at least two firing samples, has $count", count >= 2)
        }
        for (key in files.keys) assertTrue("app: no harmless edit is listed for $key", quiet.any { it.file == key })
    }

    @Test
    fun `every rule fires on each of its edited samples`() {
        val byName = rules.associateBy { it.name }
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse("app: keyword pin rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }

    @Test
    fun `no rule fires on a harmless edit`() {
        for (sample in quiet) {
            for (rule in rules.filter { it.file == sample.file }) {
                assertTrue("app: keyword pin rule ${rule.name} must stay quiet on the harmless edit '${sample.old}'", rule.holds(codeOf(sample.file, sample.old, sample.new)))
            }
        }
    }

    @Test
    fun `a sample whose target text is missing fails by name`() {
        val thrown = assertThrows("app: a missing target must fail", IllegalStateException::class.java) { edit("val a = 1", "no such text", "x") }
        assertTrue("app: the failure must name the lost text, got ${thrown.message}", thrown.message!!.contains("no such text"))
    }
}
