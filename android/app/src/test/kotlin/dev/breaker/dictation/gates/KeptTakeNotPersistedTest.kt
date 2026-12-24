package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins that the kept take of a failed recording lives in memory only and is dropped where it must be:
 * the keep file names no file, log, saved-state, history or sync type; it holds one slot; the runner
 * clears it when a newer take begins and when a take is cancelled; and the tile sends it again only from
 * the tap on a failed tile (never from a press of the microphone). It works like `HostGateNoticeTest`:
 * the rules read the real files with comments and literal text removed by the shared scanner, each rule
 * holds on the real file, is broken by at least two edited samples, and stays quiet on harmless edits.
 */
internal class KeptTakeNotPersistedTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"
    private val files: Map<String, String> = mapOf(
        "kept" to dir + "wiring/KeptTake.kt",
        "runner" to dir + "wiring/DictationRunner.kt",
        "coord" to dir + "wiring/TileCoordinator.kt",
        "comp" to dir + "wiring/DictationComponent.kt",
    )

    private class Rule(val name: String, val file: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)
    private class Quiet(val file: String, val old: String, val new: String)

    /** The pattern must match the code exactly [times] times. */
    private fun rx(name: String, file: String, pattern: String, times: Int = 1) =
        Rule(name, file) { Regex(pattern).findAll(it).count() == times }

    private val slotLine: String = "private val slot = AtomicReference<Kept?>(null)"
    private val beginClear: String = "        kept?.clear()  // a newer take replaces the kept one: old audio is never sent by a new recording\n"
    private val cancelClear: String = "kept?.clear()  // a cancel, a switch-off and a service end all drop what was kept"

    private val rules: List<Rule> = listOf(
        rx("THE_KEEP_NAMES_NO_FILE_TYPE", "kept", """\b(File|FileOutputStream|FileWriter|RandomAccessFile|Files|Paths|ObjectOutputStream)\b""", 0),
        rx("THE_KEEP_NAMES_NO_LOG_OR_PRINT", "kept", """\b(Log|Logger|println|print|printStackTrace)\b""", 0),
        rx(
            "THE_KEEP_NAMES_NO_SAVED_STATE_OR_STORE_TYPE", "kept",
            """\b(Bundle|Parcel|Parcelable|Serializable|SharedPreferences|HistoryStore|SettingsStore|SyncService|Transcription)\b""", 0,
        ),
        rx("THE_KEEP_IS_ONE_SLOT", "kept", """\bAtomicReference<Kept\?>"""),
        rx("A_NEWER_BEGIN_CLEARS_THE_KEEP", "runner", """\bcompareAndSet\s*\(\s*idle\s*,\s*recording\s*\)\s*\)\s*return\s+BeginResult\.Refused\s*\(\s*RunnerSentences\.BUSY\s*\)\s*kept\s*\?\.\s*clear\s*\(\s*\)"""),
        rx("A_CANCEL_CLEARS_THE_KEEP", "runner", """\bfun\s+cancel\s*\(\s*\)\s*\{\s*kept\s*\?\.\s*clear\s*\(\s*\)"""),
        rx("ONLY_THE_FAILED_TILE_TAP_SENDS_THE_KEEP", "coord", """\bonSend\s*\(\s*true\s*\)"""),
        rx("THE_FAILED_TILE_TAP_ASKS_THE_GATE_FIRST", "coord", """\bretryTapUsed\s*\(\s*portCalls\s*\.\s*keptNow\s*\(\s*\)\s*,\s*\{\s*portCalls\s*\.\s*refusal\s*\(\s*\)\s*\}"""),
        rx("THE_KEEP_IS_OFFERED_ONLY_WHEN_THE_RULE_SAYS_SO", "comp", """\bonFailedAudio\s*=\s*\{\s*audio\s*->\s*if\s*\(\s*keepFailedServerTake\s*\(\s*\)\s*\)\s*kept\s*\.\s*keep\s*\(\s*audio\s*\)\s*\}"""),
        rx("THE_RUNNER_GETS_THE_KEEP", "comp", """\bbuilt\s*\.\s*kept\s*=\s*kept\b"""),
    )
    private val firing: List<Sample> = listOf(
        Sample("THE_KEEP_NAMES_NO_FILE_TYPE", "private val tooLong = AtomicBoolean(false)", "private val tooLong = AtomicBoolean(false)\n    private val spool = java.io.File(\"x\")"),
        Sample("THE_KEEP_NAMES_NO_FILE_TYPE", "import java.util.concurrent.atomic.AtomicBoolean", "import java.util.concurrent.atomic.AtomicBoolean\nimport java.io.FileOutputStream"),
        Sample("THE_KEEP_NAMES_NO_LOG_OR_PRINT", "fun clear() {", "fun clear() {\n        println(1)"),
        Sample("THE_KEEP_NAMES_NO_LOG_OR_PRINT", "fun clear() {", "fun clear() {\n        Log.d(\"k\", \"x\")"),
        Sample("THE_KEEP_NAMES_NO_SAVED_STATE_OR_STORE_TYPE", slotLine, "private val bundle: Bundle? = null\n    $slotLine"),
        Sample("THE_KEEP_NAMES_NO_SAVED_STATE_OR_STORE_TYPE", "enum class KeptState { NONE, KEPT, TOO_LONG }", "enum class KeptState { NONE, KEPT, TOO_LONG }\nprivate val h: HistoryStore? = null"),
        Sample("THE_KEEP_IS_ONE_SLOT", slotLine, "$slotLine\n    private val second = AtomicReference<Kept?>(null)"),
        Sample("THE_KEEP_IS_ONE_SLOT", slotLine, "private val slot = ArrayList<Kept>()"),
        Sample("A_NEWER_BEGIN_CLEARS_THE_KEEP", beginClear, ""),
        Sample("A_NEWER_BEGIN_CLEARS_THE_KEEP", "kept?.clear()  // a newer take replaces", "kept?.endRetry()  // a newer take replaces"),
        Sample("A_CANCEL_CLEARS_THE_KEEP", cancelClear, ""),
        Sample("A_CANCEL_CLEARS_THE_KEEP", cancelClear, "kept?.endRetry()  // a cancel, a switch-off and a service end all drop what was kept"),
        Sample("ONLY_THE_FAILED_TILE_TAP_SENDS_THE_KEEP", "onSend(true)", "onSend()"),
        Sample("ONLY_THE_FAILED_TILE_TAP_SENDS_THE_KEEP", "onSend(true)", "onSend(true); onSend(true)"),
        Sample("THE_FAILED_TILE_TAP_ASKS_THE_GATE_FIRST", "retryTapUsed(", "retryTap("),
        Sample("THE_FAILED_TILE_TAP_ASKS_THE_GATE_FIRST", "{ portCalls.refusal() }", "{ null }"),
        Sample("THE_FAILED_TILE_TAP_ASKS_THE_GATE_FIRST", "retryTapUsed(portCalls.keptNow(),", "retryTapUsed(true,"),
        Sample("THE_KEEP_IS_OFFERED_ONLY_WHEN_THE_RULE_SAYS_SO", "if (keepFailedServerTake()) kept.keep(audio)", "kept.keep(audio)"),
        Sample("THE_KEEP_IS_OFFERED_ONLY_WHEN_THE_RULE_SAYS_SO", "if (keepFailedServerTake()) kept.keep(audio)", "if (true) kept.keep(audio)"),
        Sample("THE_RUNNER_GETS_THE_KEEP", "built.kept = kept", "built.kept = null"),
        Sample("THE_RUNNER_GETS_THE_KEEP", "        built.kept = kept\n", ""),
    )
    private val quiet: List<Quiet> = listOf(
        Quiet("kept", "/** 120 seconds at 16,000", "/** File Log println Bundle HistoryStore 120 seconds at 16,000"),
        Quiet("runner", "/** Drops the kept take and overwrites it (sign-out). */", "/** Drops the kept take; no kept?.clear() here (sign-out). */"),
        Quiet("coord", "/** The user ended the take: finish, transcribe and send it.", "/** The user ended the take: onSend(true) retryTapUsed( finish, transcribe and send it."),
        Quiet("comp", "/** True when the audio of a failed take is kept", "/** built.kept = kept if (true) kept.keep(audio) True when the audio of a failed take is kept"),
    )

    private fun edit(text: String, old: String, new: String): String {
        val at = text.indexOf(old)
        check(at >= 0) { "app: a keep gate sample lost its text '$old'" }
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
        assertEquals("app: a keep rule name is used twice", names.toSet().size, names.size)
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", names.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val count = firing.count { it.rule == rule.name }
            assertTrue("app: keep rule ${rule.name} needs at least two firing samples, has $count", count >= 2)
        }
        for (key in files.keys) assertTrue("app: no harmless edit is listed for $key", quiet.any { it.file == key })
    }

    @Test
    fun `every rule fires on each of its edited samples`() {
        val byName = rules.associateBy { it.name }
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            val code = codeOf(rule.file, sample.old, sample.new)
            assertFalse("app: keep rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(code))
        }
    }

    @Test
    fun `no rule fires on a harmless edit`() {
        for (sample in quiet) {
            for (rule in rules.filter { it.file == sample.file }) {
                val code = codeOf(sample.file, sample.old, sample.new)
                assertTrue("app: keep rule ${rule.name} must stay quiet on the harmless edit '${sample.old}' => '${sample.new}'", rule.holds(code))
            }
        }
    }

    @Test
    fun `a sample whose target text is missing fails by name`() {
        val thrown = assertThrows("app: a missing target must fail", IllegalStateException::class.java) { edit("val a = 1", "no such text", "x") }
        assertTrue("app: the failure must name the lost text, got ${thrown.message}", thrown.message!!.contains("no such text"))
    }
}
