package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the level path of the training screens in the one Android file that builds it, because no JVM test builds the
 * screens. The training capture is wrapped in a level tap, the tap's feed is a home level feed, and that feed sets the
 * training mic's level and reads the recording flag of the training flow. The rules read the real file with comments
 * and literal text removed by the shared scanner. Each rule holds on the real file, is broken by an edited sample, and
 * stays true on a spacing or comment edit; an edit whose target text is missing fails by naming that text.
 */
internal class TrainingLevelWiringGateTest {

    private val file: String = "kotlin/dev/breaker/dictation/wiring/TrainingScreens.kt"

    private val wrapped: String =
        """\bcapture\s*=\s*LevelTap\s*\(\s*MicCapture\s*\(\s*app\s*\.\s*compositionRoot\s*\.\s*micSource\s*,[\s\S]*?\)\s*,\s*levels\s*,?\s*\)"""
    private val bare: String = """\bcapture\s*=\s*MicCapture\s*\("""
    private val feed: String =
        """\blevels\s*:\s*HomeLevelFeed\s+by\s+lazy\s*\{\s*HomeLevelFeed\s*\(\s*onLevel\s*=\s*\{\s*level\s*->\s*mic\s*\.\s*setLevel\s*\(\s*level\s*\)\s*\}""" +
            """\s*,\s*main\s*=\s*posts\s*,\s*isRecording\s*=\s*\{\s*flow\s*\.\s*isRecording\s*\(\s*\)\s*\}\s*,?\s*\)\s*\}"""

    private class Rule(val name: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val target: String, val replacement: String)
    private class Quiet(val target: String, val replacement: String)

    /** The pattern must match the code exactly [times] times. */
    private fun rx(name: String, pattern: String, times: Int = 1) =
        Rule(name) { Regex(pattern).findAll(it).count() == times }

    private val rules: List<Rule> = listOf(
        rx("TRAINING_CAPTURE_IS_LEVEL_TAPPED", wrapped),
        rx("TRAINING_CAPTURE_IS_NEVER_BARE", bare, times = 0),
        rx("TRAINING_LEVEL_FEED_SETS_THE_TRAINING_MIC", feed),
    )

    private val firing: List<Sample> = listOf(
        Sample("TRAINING_CAPTURE_IS_LEVEL_TAPPED", "capture = LevelTap(", "capture = MicCapture("),
        Sample("TRAINING_CAPTURE_IS_LEVEL_TAPPED", "                levels,\n            ),", "                null,\n            ),"),
        Sample(
            "TRAINING_CAPTURE_IS_NEVER_BARE",
            "capture = LevelTap(\n                MicCapture(app.compositionRoot.micSource, onTakeEnded = { failure -> handoff.deliver(failure) }),\n                levels,\n            ),",
            "capture = MicCapture(app.compositionRoot.micSource, onTakeEnded = { failure -> handoff.deliver(failure) }),",
        ),
        Sample("TRAINING_LEVEL_FEED_SETS_THE_TRAINING_MIC", "isRecording = { flow.isRecording() }", "isRecording = { true }"),
        Sample("TRAINING_LEVEL_FEED_SETS_THE_TRAINING_MIC", "onLevel = { level -> mic.setLevel(level) }", "onLevel = { level -> mic.setLevel(0f) }"),
    )

    private val quiet: List<Quiet> = listOf(
        Quiet("capture = LevelTap(", "capture =\n                LevelTap("),
        Quiet("                levels,\n            ),", "                levels, // the training level feed\n            ),"),
        Quiet("isRecording = { flow.isRecording() }", "isRecording = { flow.isRecording() /* the flag of the take */ }"),
    )

    /** The target text replaced by the replacement at its first place; fails by naming the text when it is not there. */
    private fun edit(text: String, target: String, replacement: String): String {
        val at = text.indexOf(target)
        check(at >= 0) { "app: a training level sample lost its text '$target'" }
        return text.substring(0, at) + replacement + text.substring(at + target.length)
    }

    private fun raw(): String = AppSourceFiles.mainFile(file)

    private fun codeOf(target: String? = null, replacement: String = ""): String =
        AppSourceFiles.strip(if (target == null) raw() else edit(raw(), target, replacement)).code

    @Test
    fun `every rule holds on the real training screens file`() {
        val code = codeOf()
        assertTrue("app: the training screens file has no code to read", code.isNotBlank())
        for (rule in rules) assertTrue("app: ${rule.name} does not hold on the real training screens file", rule.holds(code))
    }

    @Test
    fun `each rule has at least one firing sample and every firing sample breaks its rule`() {
        val byName = rules.associateBy { it.name }
        assertEquals("app: a rule name is repeated", rules.size, byName.size)
        for (rule in rules) assertTrue("app: ${rule.name} has no firing sample", firing.any { it.rule == rule.name })
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse(
                "app: ${sample.rule} must fire on the edit '${sample.target}' => '${sample.replacement}'",
                rule.holds(codeOf(sample.target, sample.replacement)),
            )
        }
    }

    @Test
    fun `no rule fires on a spacing or comment edit`() {
        for (sample in quiet) {
            for (rule in rules) {
                assertTrue(
                    "app: ${rule.name} must stay true on the harmless edit '${sample.target}' => '${sample.replacement}'",
                    rule.holds(codeOf(sample.target, sample.replacement)),
                )
            }
        }
    }

    @Test
    fun `a sample whose target text is missing fails by naming that text`() {
        val error = assertThrows(IllegalStateException::class.java) { edit(raw(), "no such text in the training screens", "x") }
        assertTrue("app: the error did not name the missing text: ${error.message}", error.message!!.contains("no such text in the training screens"))
    }
}
