package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Home screen's server row is filled from the app's effective address.
 *
 * The wiring is the `serverAddress` argument of the `createHomeView` call in `host/LauncherEntry.kt`.
 * It must be the composition root's `serverUrl`, the same effective address that sync, the status ask
 * and the sign-in start read. It must not be a literal, a blank default or the stored entry one read.
 * Each rule reads the real main source with comments and literal text blanked by the shared scanner.
 * Each sample is the real text with one edit, and the rule must fire on it.
 */
internal class HomeServerAddressGateTest {

    private val file: String = "host/LauncherEntry.kt"

    private val wiringText: String = "serverAddress = { app.compositionRoot.serverUrl() },"

    /** The one wiring: the Home view's address is the root's effective address, read on each drawing. */
    private val wiring: Regex = Regex(
        """\bserverAddress\s*=\s*\{\s*app\s*\.\s*compositionRoot\s*\.\s*serverUrl\s*\(\s*\)\s*\}\s*,""",
    )

    /** An edit of the real text that must break the wiring rule. */
    private class Sample(val target: String, val replacement: String)

    /** An edit of the real text that must keep the wiring rule. */
    private class Quiet(val target: String, val replacement: String)

    private val samples: List<Sample> = listOf(
        Sample(wiringText, "serverAddress = { \"\" },"),
        Sample(wiringText, "serverAddress = { app.settingsStore.load().serverUrl },"),
        Sample(wiringText, ""),
    )

    private val quietEdits: List<Quiet> = listOf(
        Quiet(wiringText, "serverAddress={app.compositionRoot.serverUrl()},"),
        Quiet(wiringText, "serverAddress =\n                { app.compositionRoot.serverUrl() },"),
    )

    /** The raw text of the wiring file; fails by name when the file is missing. */
    private fun text(): String = checkNotNull(AppSourceFiles.mainKotlinSources()[file]) {
        "app: the Home wiring file $file is missing"
    }

    /** The first occurrence of [target] replaced by [replacement]; fails by name when the target text is not there. */
    private fun edit(source: String, target: String, replacement: String): String {
        val at = source.indexOf(target)
        check(at >= 0) { "app: a Home address gate sample lost its text '$target'" }
        return source.substring(0, at) + replacement + source.substring(at + target.length)
    }

    private fun codeOf(source: String): String = AppSourceFiles.strip(source).code

    @Test
    fun `the home view takes the effective address on the real wiring file`() {
        assertEquals(
            "app: the Home address wiring must appear exactly once in $file",
            1,
            wiring.findAll(codeOf(text())).count(),
        )
    }

    @Test
    fun `a literal, the stored entry one or a missing argument breaks the wiring rule`() {
        for (sample in samples) {
            val edited = codeOf(edit(text(), sample.target, sample.replacement))
            assertEquals(
                "app: the Home address wiring rule did not fire on '${sample.replacement}'",
                0,
                wiring.findAll(edited).count(),
            )
        }
    }

    @Test
    fun `spacing and a line break keep the wiring rule`() {
        for (quiet in quietEdits) {
            val edited = codeOf(edit(text(), quiet.target, quiet.replacement))
            assertEquals(
                "app: the Home address wiring rule fired on the harmless edit '${quiet.replacement}'",
                1,
                wiring.findAll(edited).count(),
            )
        }
    }
}
