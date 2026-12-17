package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The source pins for the reset hook in the sign-in wiring: the sign-in host sets the reset callback on the switch
 * view it builds, and the mount passes the reset host's open to the sign-in host. The pins read the wiring source
 * with comments and literals removed. Each mutant is the same text with the pinned hook removed, and the pin must
 * find nothing in it.
 */
class ResetHookPinTest {

    private val signIn: String = AppSourceFiles.strip(
        AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/SignInHostWiring.kt"),
    ).code

    private val switchHandOff = Regex(
        """\(\s*view\s+as\?\s+dev\.breaker\.dictation\.ui\.CompleteResetSwitch\s*\)\s*\?\.\s*onCompleteReset\s*=\s*onCompleteReset\b""",
    )

    private val mountHandOff = Regex(
        """closeToHome,\s*reset\?\.let\s*\{\s*shown\s*->\s*\{\s*shown\.open\(\)\s*\}\s*\}\s*\)""",
    )

    private fun count(pin: Regex, text: String): Int = pin.findAll(text).count()

    @Test
    fun `the sign-in host sets the reset callback on the switch view exactly once`() {
        assertEquals("app: the sign-in host must set onCompleteReset on the switch view once", 1, count(switchHandOff, signIn))
    }

    @Test
    fun `a sign-in host with the switch hand-off removed is refused`() {
        val removed = switchHandOff.replace(signIn, "")
        assertTrue("app: the removal did not change the sign-in host text", removed != signIn)
        assertEquals("app: the pin accepted a sign-in host with no switch hand-off", 0, count(switchHandOff, removed))
    }

    @Test
    fun `the mount passes the reset host's open to the sign-in host exactly once`() {
        assertEquals("app: the mount must pass the reset open to the sign-in host once", 1, count(mountHandOff, signIn))
    }

    @Test
    fun `a mount that passes no reset callback is refused`() {
        val nulled = mountHandOff.replace(signIn, "closeToHome, null)")
        assertTrue("app: the replacement did not change the sign-in host text", nulled != signIn)
        assertEquals("app: the pin accepted a mount that passes null", 0, count(mountHandOff, nulled))
    }
}
