package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the lines of `host/TileHost.kt` that feed the record gate, because no JVM test can run them: the gate
 * reads "the server answered up" from the probe's cached answer only (never a dial) and "signed in" from the
 * held session flag only (never the stored file), and the keep hint is wired. It works like `HostGateNoticeTest`:
 * the rules read the real file with comments and literal text removed by the shared scanner, each rule holds,
 * is broken by at least two edited samples, and stays quiet on harmless edits.
 */
internal class RecordGateInputsPinTest {

    private val file: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"

    private class Rule(val name: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)

    private fun rx(name: String, pattern: String, times: Int = 1) =
        Rule(name) { Regex(pattern).findAll(it).count() == times }

    private val up: String = "serverAnsweredUp = { root.probe.cachedAnswer(root.serverUrl()) == true },"
    private val session: String = "signedIn = { root.sessionLive.liveNow() },"
    private val hint: String = "root.keepFailedServerTakeHint = { recordReady.keepsFailedServerTake() }"

    private val rules: List<Rule> = listOf(
        rx("THE_GATE_READS_ONLY_A_RECENT_UP_ANSWER", """\bserverAnsweredUp\s*=\s*\{\s*root\s*\.\s*probe\s*\.\s*cachedAnswer\s*\(\s*root\s*\.\s*serverUrl\s*\(\s*\)\s*\)\s*==\s*true\s*\}"""),
        rx("THE_GATE_READS_THE_HELD_SESSION", """\bsignedIn\s*=\s*\{\s*root\s*\.\s*sessionLive\s*\.\s*liveNow\s*\(\s*\)\s*\}"""),
        rx("THE_GATE_NEVER_DIALS_OR_READS_THE_STORED_SESSION", """\b(isServerReachable|currentSession|currentAddressedSession)\b""", 0),
        rx("THE_KEEP_HINT_IS_WIRED", """\broot\s*\.\s*keepFailedServerTakeHint\s*=\s*\{\s*recordReady\s*\.\s*keepsFailedServerTake\s*\(\s*\)\s*\}"""),
    )
    private val firing: List<Sample> = listOf(
        Sample("THE_GATE_READS_ONLY_A_RECENT_UP_ANSWER", up, "serverAnsweredUp = { root.probe.cachedAnswer(root.serverUrl()) != false },"),
        Sample("THE_GATE_READS_ONLY_A_RECENT_UP_ANSWER", up, "serverAnsweredUp = { true },"),
        Sample("THE_GATE_READS_THE_HELD_SESSION", session, "signedIn = { true },"),
        Sample("THE_GATE_READS_THE_HELD_SESSION", session, "signedIn = { root.authService.currentSession() != null },"),
        Sample("THE_GATE_NEVER_DIALS_OR_READS_THE_STORED_SESSION", session, "signedIn = { root.authService.currentSession() != null },"),
        Sample("THE_GATE_NEVER_DIALS_OR_READS_THE_STORED_SESSION", up, "serverAnsweredUp = { root.probe.isServerReachable() },"),
        Sample("THE_KEEP_HINT_IS_WIRED", hint, "root.keepFailedServerTakeHint = { true }"),
        Sample("THE_KEEP_HINT_IS_WIRED", hint + "\n", ""),
    )
    private val quiet: List<Pair<String, String>> = listOf(
        up to "serverAnsweredUp = { root.probe.cachedAnswer(root.serverUrl()) == true }, // != false isServerReachable",
        session to "signedIn = { root.sessionLive.liveNow() }, /* currentSession() */",
    )

    private fun edit(text: String, old: String, new: String): String {
        val at = text.indexOf(old)
        check(at >= 0) { "app: a record gate input sample lost its text '$old'" }
        return text.substring(0, at) + new + text.substring(at + old.length)
    }
    private fun raw(): String = AppSourceFiles.mainFile(file)
    private fun codeOf(old: String? = null, new: String = ""): String =
        AppSourceFiles.strip(if (old == null) raw() else edit(raw(), old, new)).code

    @Test
    fun `every rule holds on the real file`() {
        assertTrue("app: $file was read as empty", codeOf().isNotBlank())
        for (rule in rules) assertTrue("app: $file breaks rule ${rule.name}", rule.holds(codeOf()))
    }

    @Test
    fun `the firing samples cover each rule at least twice`() {
        val names = rules.map { it.name }
        assertEquals("app: a gate input rule name is used twice", names.toSet().size, names.size)
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", names.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val count = firing.count { it.rule == rule.name }
            assertTrue("app: gate input rule ${rule.name} needs at least two firing samples, has $count", count >= 2)
        }
    }

    @Test
    fun `every rule fires on each of its edited samples`() {
        val byName = rules.associateBy { it.name }
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse("app: gate input rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(sample.old, sample.new)))
        }
    }

    @Test
    fun `no rule fires on a harmless edit`() {
        for ((old, new) in quiet) {
            for (rule in rules) {
                assertTrue("app: gate input rule ${rule.name} must stay quiet on the harmless edit '$old' => '$new'", rule.holds(codeOf(old, new)))
            }
        }
    }

    @Test
    fun `a sample whose target text is missing fails by name`() {
        val thrown = assertThrows("app: a missing target must fail", IllegalStateException::class.java) { edit("val a = 1", "no such text", "x") }
        assertTrue("app: the failure must name the lost text, got ${thrown.message}", thrown.message!!.contains("no such text"))
    }
}
