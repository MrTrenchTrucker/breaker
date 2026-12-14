package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins three lines of idle wake listening that no JVM test can reach through the Android host: a begin refused as
 * taken tells idle listening to wait, a heard wake reads the Voice control switch again, and the keyword
 * download's Done reaches idle listening. The rules read the real files with comments and literal text removed
 * by the shared scanner. Each rule holds on the real file, fires on at least two edited samples and stays quiet
 * on a harmless edit; an edit whose target text is missing fails by name. The behaviour is proven by
 * `WakeYieldOnTakenBeginTest` and `WakeVoiceControlSwitchTest`.
 */
internal class WakeHookPinsTest {

    private val handler: String = "kotlin/dev/breaker/dictation/wiring/PhraseSendHandler.kt"
    private val wake: String = "kotlin/dev/breaker/dictation/wiring/WakeListening.kt"
    private val host: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"
    private val keywordHost: String = "kotlin/dev/breaker/dictation/host/KeywordHost.kt"

    private class Rule(val name: String, val file: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)

    private fun count(code: String, pattern: String): Int = Regex(pattern).findAll(code).count()

    private val rules: List<Rule> = listOf(
        Rule("A_TAKEN_BEGIN_TELLS_IDLE_LISTENING_TO_WAIT", handler) { code ->
            count(code, """\bBeginResult\s*\.\s*Taken\s*->\s*handler\s*\.\s*afterTaken\s*\(\s*\)""") == 1 &&
                count(code, """\bBeginResult\s*\.\s*Recording\s*->\s*handler\s*\.\s*begun\s*\(\s*sendEntry\s*\)""") == 1 &&
                count(code, """\belse\s*->\s*handler\s*\.\s*afterTake\s*\(\s*\)""") == 1
        },
        Rule("A_HEARD_WAKE_READS_THE_SWITCH_AGAIN", wake) { code ->
            count(code, """\bstopListening\s*\(\s*\)\s*if\s*\(\s*ask\s*\(\s*switchOn\s*\)\s*\)\s*post\s*\{\s*onWake\s*\(\s*\)\s*\}""") == 1
        },
        Rule("THE_KEYWORD_DONE_NUDGES_IDLE_LISTENING_IN_THE_HOST", host) { code ->
            count(code, """\)\s*\.\s*also\s*\{\s*keyword\s*\.\s*onDone\s*=\s*\{\s*wake\s*\.\s*nudge\s*\(\s*\)\s*\}\s*\}""") == 1
        },
        Rule("THE_KEYWORD_HOST_CALLS_ITS_DONE_HOOK_AFTER_A_DOWNLOAD", keywordHost) { code ->
            count(code, """\bvar\s+onDone\s*:\s*\(\s*\)\s*->\s*Unit\s*=\s*\{\s*\}""") == 1 &&
                count(code, """\bthenOnDone\s*\(\s*onFinished\s*\)\s*\{\s*onDone\s*\(\s*\)\s*\}""") == 1
        },
    )

    private val byName: Map<String, Rule> = rules.associateBy { it.name }

    private val firing: List<Sample> = listOf(
        Sample("A_TAKEN_BEGIN_TELLS_IDLE_LISTENING_TO_WAIT", "BeginResult.Taken -> handler.afterTaken()", "BeginResult.Taken -> handler.afterTake()"),
        Sample("A_TAKEN_BEGIN_TELLS_IDLE_LISTENING_TO_WAIT", "            BeginResult.Taken -> handler.afterTaken()\n", ""),
        Sample("A_TAKEN_BEGIN_TELLS_IDLE_LISTENING_TO_WAIT", "else -> handler.afterTake()", "else -> Unit"),
        Sample("A_HEARD_WAKE_READS_THE_SWITCH_AGAIN", "if (ask(switchOn)) post { onWake() }", "post { onWake() }"),
        Sample("A_HEARD_WAKE_READS_THE_SWITCH_AGAIN", "if (ask(switchOn)) post { onWake() }", "if (ask(takeIdle)) post { onWake() }"),
        Sample("THE_KEYWORD_DONE_NUDGES_IDLE_LISTENING_IN_THE_HOST", ".also { keyword.onDone = { wake.nudge() } }", ""),
        Sample("THE_KEYWORD_DONE_NUDGES_IDLE_LISTENING_IN_THE_HOST", "keyword.onDone = { wake.nudge() }", "keyword.onDone = { }"),
        Sample("THE_KEYWORD_HOST_CALLS_ITS_DONE_HOOK_AFTER_A_DOWNLOAD", "thenOnDone(onFinished) { onDone() }", "onFinished"),
        Sample("THE_KEYWORD_HOST_CALLS_ITS_DONE_HOOK_AFTER_A_DOWNLOAD", "thenOnDone(onFinished) { onDone() }", "thenOnDone(onFinished) { }"),
    )

    private val quiet: List<Sample> = listOf(
        Sample("A_TAKEN_BEGIN_TELLS_IDLE_LISTENING_TO_WAIT", "BeginResult.Taken -> handler.afterTaken()", "BeginResult.Taken -> handler.afterTaken() // F37"),
        Sample("A_HEARD_WAKE_READS_THE_SWITCH_AGAIN", "if (ask(switchOn)) post { onWake() }", "if (ask(switchOn)) post { onWake() } // read again"),
        Sample("THE_KEYWORD_DONE_NUDGES_IDLE_LISTENING_IN_THE_HOST", "keyword.onDone = { wake.nudge() }", "/* the keyword model */ keyword.onDone = { wake.nudge() }"),
        Sample("THE_KEYWORD_HOST_CALLS_ITS_DONE_HOOK_AFTER_A_DOWNLOAD", "thenOnDone(onFinished) { onDone() }", "thenOnDone(onFinished) { onDone() } // main thread"),
    )

    /** The comment-stripped code of [file], with [old] replaced by [new] when given; fails by name when the text is absent. */
    private fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text = AppSourceFiles.mainFile(file)
        if (old == null) return AppSourceFiles.strip(text).code
        val at = text.indexOf(old)
        check(at >= 0) { "app: a wake hook rule sample lost its text '$old' in $file" }
        return AppSourceFiles.strip(text.substring(0, at) + new + text.substring(at + old.length)).code
    }

    @Test
    fun `every wake hook rule holds on the real file`() {
        for (rule in rules) {
            assertTrue("app: ${rule.file} was read as empty", codeOf(rule.file).isNotBlank())
            assertTrue("app: ${rule.file} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
        }
    }

    @Test
    fun `the firing samples cover each rule at least twice and each rule has a quiet sample`() {
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", rules.map { it.name }.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val hits = firing.count { it.rule == rule.name }
            assertTrue("app: wake hook rule ${rule.name} needs at least two firing samples, has $hits", hits >= 2)
            assertTrue("app: wake hook rule ${rule.name} has no quiet sample", quiet.any { it.rule == rule.name })
        }
    }

    @Test
    fun `every wake hook rule fires on each of its edited samples`() {
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse("app: wake hook rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }

    @Test
    fun `no wake hook rule fires on a harmless edit`() {
        for (sample in quiet) {
            val rule = byName.getValue(sample.rule)
            assertTrue("app: wake hook rule ${sample.rule} fired on the harmless edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }
}
