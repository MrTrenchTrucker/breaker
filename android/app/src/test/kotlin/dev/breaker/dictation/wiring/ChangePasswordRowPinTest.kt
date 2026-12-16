package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The source pin for the change-password hand-off: the launcher sets its callback on the settings view the factory
 * returns, after that factory call. The pin reads the launcher's source text. The mutant is the same text with that
 * hand-off removed, and the pin must refuse it.
 */
class ChangePasswordRowPinTest {

    private val handOff = Regex(
        """\)\s*\.also\s*\{\s*\(\s*it\s+as\?\s+dev\.breaker\.dictation\.ui\.ChangePasswordRow\s*\)\s*\?\.\s*onChangePassword\s*=\s*onChangePassword\s*\}""",
    )

    private val launcher: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/host/LauncherEntry.kt")

    @Test
    fun `the launcher sets the change-password callback on the settings view it builds`() {
        assertTrue("app: the launcher does not hand onChangePassword to the settings view", handOff.containsMatchIn(launcher))
    }

    @Test
    fun `a launcher with the hand-off removed is refused`() {
        val removed = handOff.replace(launcher, ")")
        assertTrue("app: the removal did not change the launcher text", removed != launcher)
        assertFalse("app: the pin accepted a launcher with no hand-off", handOff.containsMatchIn(removed))
    }
}
