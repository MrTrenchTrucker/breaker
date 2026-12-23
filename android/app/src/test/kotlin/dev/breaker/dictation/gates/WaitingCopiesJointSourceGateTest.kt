package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the joints of the waiting step that no JVM behaviour test reaches, because they live in the Android
 * application sources: the app sets the step on the root once the root is built, the root hands it to the
 * account key ports, and the change-password mount reads the count of lost results. Each control removes the
 * pinned text from a copy of the source and requires the pin to find nothing in that copy.
 */
internal class WaitingCopiesJointSourceGateTest {

    private val appCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerApp.kt")).code
    private val rootCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerCompositionRoot.kt")).code
    private val mountCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/ChangePasswordHostWiring.kt")).code

    private val appPin: String = "it.rekey.waiting = { it.convertWaitingCopies(syncService) }"
    private val rootPin: String = "accountKeyPorts(credentialVault, rekey.crypto, rekey.converter, rekey.waitingCopies)"
    private val mountPin: String = "server?.lastLostResults ?: 0"

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    @Test
    fun `the app sets the waiting step on the root exactly once`() {
        assertEquals("app: the waiting step must be set exactly once", 1, occurrences(appCode, appPin))
    }

    @Test
    fun `the root hands the waiting step to the account key ports exactly once`() {
        assertEquals("app: the root must hand the waiting step on exactly once", 1, occurrences(rootCode, rootPin))
    }

    @Test
    fun `the mount reads the count of lost results exactly once`() {
        assertEquals("app: the mount must read the lost count exactly once", 1, occurrences(mountCode, mountPin))
    }

    @Test
    fun `a copy without the waiting step line reports the pin missing`() {
        assertEquals(0, occurrences(appCode.replace(appPin, ""), appPin))
    }

    @Test
    fun `a copy of the root without the waiting step reports the pin missing`() {
        val broken = rootCode.replace(", rekey.waitingCopies)", ")")
        assertEquals(0, occurrences(broken, rootPin))
    }

    @Test
    fun `a copy of the mount without the lost count reports the pin missing`() {
        assertEquals(0, occurrences(mountCode.replace(mountPin, "0"), mountPin))
    }
}
