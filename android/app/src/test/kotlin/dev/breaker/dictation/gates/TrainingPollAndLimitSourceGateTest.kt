package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The timed status check of the training page and the take limit of the recording page are built in the app's own
 * wiring the way the app builds them. Each rule reads the stripped code of one main file, with comments and literal
 * text removed by the shared scanner. Each sample is the real text with one edit, and the rule must fire on it; each
 * quiet sample is the real text with spacing and line breaks changed, and every rule must hold on it. A sample
 * whose target text is missing fails by name, so a sample cannot go quiet by a typo.
 */
internal class TrainingPollAndLimitSourceGateTest {

    private val installFile: String = "wiring/TrainingFlowInstall.kt"
    private val flowFile: String = "wiring/TrainingFlow.kt"
    private val screensFile: String = "wiring/TrainingScreens.kt"
    private val factsFile: String = "wiring/TrainingFacts.kt"

    private val fixedInterval: Regex = Regex("""\bval\s+INTERVAL_MS\s*:\s*Long\s*=\s*5_000L\b""")
    private val checkQueued: Regex = Regex("""\bdelayed\s*\.\s*postDelayed\s*\(\s*INTERVAL_MS\s*\)""")
    private val leaveTakesBack: Regex = Regex("""\btraining\s*=\s*false\s*clock\s*\.\s*stop\s*\(\s*\)""")
    private val settleArms: Regex = Regex(
        """newStep\s*==\s*TrainingControl\s*\.\s*STEP_QUEUED\s*\|\|\s*newStep\s*==\s*TrainingControl\s*\.\s*STEP_RUNNING\s*\)\s*\)""" +
            """\s*clock\s*\.\s*arm\s*\(\s*\)\s*else\s*clock\s*\.\s*stop\s*\(\s*\)""",
    )
    private val posts: Regex = Regex("""\bval\s+posts\s*=\s*MainLooperPost\s*\(\s*\)""")
    private val mainOnPosts: Regex = Regex("""\bmain\s*=\s*posts\s*,""")
    private val delayedOnPosts: Regex = Regex("""\bdelayed\s*=\s*posts\s*,""")
    private val minBound: Regex = Regex("""\bminSeconds\s*=\s*RecorderBounds\s*\.\s*MIN_SECONDS\b""")
    private val maxBound: Regex = Regex("""\bmaxSeconds\s*=\s*RecorderBounds\s*\.\s*MAX_SECONDS\b""")

    private class Rule(val name: String, val holds: (Map<String, String>) -> Boolean)

    /** An edit of [file] (the text [from] replaced by [to]) that must break the rule named [rule]. */
    private class Sample(val rule: String, val file: String, val from: String, val to: String)

    /** An edit of [file] (the text [from] replaced by [to]) that leaves every rule true. */
    private class Quiet(val file: String, val from: String, val to: String)

    private val rules: List<Rule> = listOf(
        Rule("THE_CHECK_IS_QUEUED_AT_THE_FIXED_INTERVAL") { sources ->
            val install: String = sources[installFile] ?: return@Rule false
            fixedInterval.containsMatchIn(install) && checkQueued.containsMatchIn(install)
        },
        Rule("LEAVING_THE_PAGE_TAKES_THE_CHECK_BACK") { sources ->
            leaveTakesBack.containsMatchIn(sources[flowFile] ?: return@Rule false)
        },
        Rule("A_WAITING_JOB_ARMS_THE_NEXT_CHECK_AND_ANY_OTHER_STEP_STOPS_IT") { sources ->
            settleArms.containsMatchIn(sources[flowFile] ?: return@Rule false)
        },
        Rule("THE_SCREENS_QUEUE_CHECKS_ON_THE_ONE_MAIN_LOOPER") { sources ->
            val screens: String = sources[screensFile] ?: return@Rule false
            posts.containsMatchIn(screens) && mainOnPosts.containsMatchIn(screens) && delayedOnPosts.containsMatchIn(screens) &&
                Regex("""MainLooperPost\s*\(""").findAll(screens).count() == 1
        },
        Rule("THE_RECORD_FACTS_TAKE_THE_LIMITS_FROM_THE_RECORDER") { sources ->
            val facts: String = sources[factsFile] ?: return@Rule false
            minBound.containsMatchIn(facts) && maxBound.containsMatchIn(facts)
        },
    )

    private val firing: List<Sample> = listOf(
        Sample("THE_CHECK_IS_QUEUED_AT_THE_FIXED_INTERVAL", installFile, "postDelayed(INTERVAL_MS)", "postDelayed(5_000L)"),
        Sample("LEAVING_THE_PAGE_TAKES_THE_CHECK_BACK", flowFile, "training = false", "training = true"),
        Sample("A_WAITING_JOB_ARMS_THE_NEXT_CHECK_AND_ANY_OTHER_STEP_STOPS_IT", flowFile, "clock.arm() else clock.stop()", "clock.arm()"),
        Sample("THE_SCREENS_QUEUE_CHECKS_ON_THE_ONE_MAIN_LOOPER", screensFile, "main = posts,", "main = MainLooperPost(),"),
        Sample("THE_SCREENS_QUEUE_CHECKS_ON_THE_ONE_MAIN_LOOPER", screensFile, "delayed = posts,", "delayed = MainLooperPost(),"),
        Sample("THE_RECORD_FACTS_TAKE_THE_LIMITS_FROM_THE_RECORDER", factsFile, "minSeconds = RecorderBounds.MIN_SECONDS", "minSeconds = RecorderBounds.MAX_SECONDS"),
        Sample("THE_RECORD_FACTS_TAKE_THE_LIMITS_FROM_THE_RECORDER", factsFile, "maxSeconds = RecorderBounds.MAX_SECONDS", "maxSeconds = RecorderBounds.MIN_SECONDS"),
    )

    private val quiet: List<Quiet> = listOf(
        Quiet(installFile, "postDelayed(INTERVAL_MS)", "postDelayed( INTERVAL_MS )"),
        Quiet(flowFile, "training = false", "training  =\n            false"),
        Quiet(flowFile, "clock.arm() else clock.stop()", "clock.arm()\n        else\n            clock.stop()"),
        Quiet(screensFile, "main = posts,", "main =\n            posts,"),
        Quiet(factsFile, "minSeconds = RecorderBounds.MIN_SECONDS", "minSeconds =\n            RecorderBounds.MIN_SECONDS"),
    )

    /** [from] replaced by [to] at its first place; fails by name when it is not there. */
    private fun edit(text: String, from: String, to: String): String {
        val at = text.indexOf(from)
        check(at >= 0) { "app: a poll and limit gate sample lost its text '$from'" }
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
        for (file in listOf(installFile, flowFile, screensFile, factsFile)) {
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
