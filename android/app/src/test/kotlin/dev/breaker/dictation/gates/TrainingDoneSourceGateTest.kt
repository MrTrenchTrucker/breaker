package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Done step of the training page and its check. The Done step is shown from the job's poll answer, before the
 * model is fetched, and the check on that step comes from the shared control, which is made by the overlay's
 * control mark and not drawn from a second copy of its path. Each rule reads the stripped code of one main file,
 * with comments and literal text removed by the shared scanner. Each sample is the real text with one edit, and the
 * rule must fire on it; each quiet sample is the real text with spacing and line breaks changed, and every rule must
 * hold on it. A sample whose target text is missing fails by name, so a sample cannot go quiet by a typo.
 */
internal class TrainingDoneSourceGateTest {

    private val installFile: String = "wiring/TrainingFlowInstall.kt"
    private val screensFile: String = "wiring/TrainingScreens.kt"

    private val readyCheck: Regex = Regex("""\bpolled\s*!is\s*PollResult\s*\.\s*Ready\b""")
    private val doneShown: Regex = Regex("""\bshowStep\s*\(\s*TrainingControl\s*\.\s*STEP_DONE\s*,""")
    private val markFactory: Regex = Regex("""\bControlMark\s*\.\s*create\s*\(""")
    private val markWired: Regex = Regex("""\bdoneMark\s*=\s*doneMark\s*\.\s*asView\s*\(\s*\)""")
    private val copiedPath: Regex = Regex("""\bControlArt\b""")

    private class Rule(val name: String, val holds: (Map<String, String>) -> Boolean)

    /** An edit of [file] (the text [from] replaced by [to]) that must break the rule named [rule]. */
    private class Sample(val rule: String, val file: String, val from: String, val to: String)

    /** An edit of [file] (the text [from] replaced by [to]) that leaves every rule true. */
    private class Quiet(val file: String, val from: String, val to: String)

    private val rules: List<Rule> = listOf(
        Rule("THE_DONE_STEP_IS_SHOWN_FROM_THE_POLL_ANSWER") { sources ->
            val install: String = sources[installFile] ?: return@Rule false
            val ready: Int = readyCheck.find(install)?.range?.first ?: return@Rule false
            val done: Int = doneShown.find(install)?.range?.first ?: return@Rule false
            done > ready
        },
        Rule("THE_CHECK_COMES_FROM_THE_SHARED_CONTROL") { sources ->
            val screens: String = sources[screensFile] ?: return@Rule false
            markFactory.containsMatchIn(screens) && markWired.containsMatchIn(screens) && !copiedPath.containsMatchIn(screens)
        },
    )

    private val firing: List<Sample> = listOf(
        Sample("THE_DONE_STEP_IS_SHOWN_FROM_THE_POLL_ANSWER", installFile, "showStep(TrainingControl.STEP_DONE,", "showStep(TrainingControl.STEP_QUEUED,"),
        Sample("THE_DONE_STEP_IS_SHOWN_FROM_THE_POLL_ANSWER", installFile, "if (polled !is PollResult.Ready) {", "if (polled is PollResult.Ready) {"),
        Sample("THE_CHECK_COMES_FROM_THE_SHARED_CONTROL", screensFile, "ControlMark.create(", "ControlMark.make("),
        Sample("THE_CHECK_COMES_FROM_THE_SHARED_CONTROL", screensFile, "doneMark = doneMark.asView(),", "doneMark = ControlArt.send,"),
        Sample("THE_CHECK_COMES_FROM_THE_SHARED_CONTROL", screensFile, "doneMark = doneMark.asView(),", "doneMark = doneMark.asView(), path = ControlArt.send,"),
    )

    private val quiet: List<Quiet> = listOf(
        Quiet(installFile, "showStep(TrainingControl.STEP_DONE, TrainingControl.FAIL_NONE)", "showStep(\n                TrainingControl.STEP_DONE,\n                TrainingControl.FAIL_NONE,\n            )"),
        Quiet(installFile, "if (polled !is PollResult.Ready) {", "if (polled  !is  PollResult.Ready) {"),
        Quiet(screensFile, "ControlMark.create(activity, ThemeMode.LIGHT)", "ControlMark\n        .create(\n            activity,\n            ThemeMode.LIGHT,\n        )"),
        Quiet(screensFile, "doneMark = doneMark.asView(),", "doneMark =\n                doneMark.asView(),"),
    )

    /** [from] replaced by [to] at its first place; fails by name when it is not there. */
    private fun edit(text: String, from: String, to: String): String {
        val at = text.indexOf(from)
        check(at >= 0) { "app: a training done gate sample lost its text '$from'" }
        return text.substring(0, at) + to + text.substring(at + from.length)
    }

    /** The stripped code of every main Kotlin file, by path below the package folder. */
    private fun sources(): Map<String, String> =
        AppSourceFiles.mainKotlinSources().mapValues { (_, text) -> AppSourceFiles.strip(text).code }

    private fun sourcesWith(file: String, from: String, to: String): Map<String, String> {
        val real = sources()
        val text = real[file] ?: error("app: the main file $file is missing")
        return real + (file to edit(text, from, to))
    }

    @Test
    fun `every rule holds on the real main sources`() {
        val real = sources()
        assertTrue("app: the main Kotlin sources are empty", real.isNotEmpty())
        for (file in listOf(installFile, screensFile)) {
            assertTrue("app: the main file $file has no text", real[file]?.isNotBlank() == true)
        }
        for (rule in rules) assertTrue("app: ${rule.name} does not hold on the real sources", rule.holds(real))
    }

    @Test
    fun `each sample breaks the one rule it names`() {
        for (sample in firing) {
            val rule: Rule = rules.single { it.name == sample.rule }
            assertFalse(
                "app: ${sample.rule} did not fire on '${sample.to}' in ${sample.file}",
                rule.holds(sourcesWith(sample.file, sample.from, sample.to)),
            )
        }
    }

    @Test
    fun `a quiet sample with only spacing and line breaks keeps every rule true`() {
        for (sample in quiet) {
            val changed: Map<String, String> = sourcesWith(sample.file, sample.from, sample.to)
            for (rule in rules) {
                assertTrue("app: ${rule.name} fired on a quiet change in ${sample.file}", rule.holds(changed))
            }
        }
    }
}
