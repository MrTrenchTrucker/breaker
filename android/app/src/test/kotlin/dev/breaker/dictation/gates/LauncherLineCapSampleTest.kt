package dev.breaker.dictation.gates

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Samples for the launcher line cap pin in ThemeSwitchRepaintGateTest. [lineCount] counts a text the
 * same way that pin does: the newline count, plus one line when the text does not end in a newline,
 * so a trailing newline adds no phantom line. The cap is 300 lines, inclusive.
 */
internal class LauncherLineCapSampleTest {

    private val cap: IntRange = 1..300

    private fun lineCount(text: String): Int =
        if (text.isEmpty()) 0 else text.count { it == '\n' } + (if (text.endsWith("\n")) 0 else 1)

    @Test
    fun `a sample of exactly 300 lines is within the cap`() {
        val sample: String = "val value = 1\n".repeat(300)
        assertTrue("app: a 300-line sample must be accepted by the cap", lineCount(sample) in cap)
    }

    @Test
    fun `a sample of 301 lines is over the cap and refused`() {
        val sample: String = "val value = 1\n".repeat(301)
        assertFalse("app: a 301-line sample must be refused by the cap", lineCount(sample) in cap)
    }

    @Test
    fun `the real launcher activity file is within the cap`() {
        val text: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")
        assertTrue(
            "app: SettingsLauncherActivity.kt must stay within the 300 line cap",
            lineCount(text) in cap,
        )
    }

    @Test
    fun `the ThemeSwitch cap pin names 300 lines and refuses the 301 and 400 samples`() {
        val pin: String = File(AppSourceFiles.moduleRoot, "src/test/kotlin/dev/breaker/dictation/gates/ThemeSwitchRepaintGateTest.kt").readText(Charsets.UTF_8)
        val stripped: Stripped = AppSourceFiles.strip(pin)
        assertTrue(
            "app: ThemeSwitchRepaintGateTest must pin the launcher cap at 300 lines",
            stripped.code.contains("lines in 1..300,") && stripped.literals.any { it.contains("must stay at or under 300 lines") },
        )
        val sample301: String = pin.replace("lines in 1..300,", "lines in 1..301,")
        assertFalse("app: a cap pin that allows 301 lines must be refused",
            AppSourceFiles.strip(sample301).code.contains("lines in 1..300,"))
        val sample400: String = pin.replace("lines in 1..300,", "lines in 1..400,")
        assertFalse("app: a cap pin that allows 400 lines must be refused",
            AppSourceFiles.strip(sample400).code.contains("lines in 1..300,"))
    }
}
