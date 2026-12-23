package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the two rekey joints that no JVM behaviour test reaches, because they live in the Android application
 * sources: the app sets the rekey pass on the root once the root is built, and the sign-in host wraps the auth
 * service with the rekey finish. Each control removes the pinned text from a copy of the source and requires the
 * pin to find nothing in that copy, so deleting either line turns this gate red.
 */
internal class RekeyJointsSourceGateTest {

    private val appCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerApp.kt")).code
    private val hostCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/SignInHostWiring.kt")).code

    private val passPin: String =
        "it.rekey.newPass = { dev.breaker.dictation.wiring.resealPass(it) { id -> syncService.isQueued(id) } }"
    private val wrapPin: String = "RekeyFinishingAuthService(root.authService, root.rekey.finish)"

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    @Test
    fun `the app sets the rekey pass on the root exactly once`() {
        assertEquals(
            "app: the rekey pass line must appear exactly once in the app sources",
            1,
            occurrences(appCode, passPin),
        )
    }

    @Test
    fun `the sign-in host wraps the auth service with the rekey finish exactly once`() {
        assertEquals(
            "app: the sign-in host must wrap the auth service with the rekey finish exactly once",
            1,
            occurrences(hostCode, wrapPin),
        )
    }

    @Test
    fun `a copy without the pass line reports the pin missing`() {
        val mutant = appCode.replace(passPin, "")
        assertEquals(
            "app: the copy without the rekey pass line must report the pin missing",
            0,
            occurrences(mutant, passPin),
        )
    }

    @Test
    fun `a copy without the finish wrap reports the pin missing`() {
        val mutant = hostCode.replace(wrapPin, "root.authService")
        assertEquals(
            "app: the copy without the finish wrap must report the pin missing",
            0,
            occurrences(mutant, wrapPin),
        )
    }
}
