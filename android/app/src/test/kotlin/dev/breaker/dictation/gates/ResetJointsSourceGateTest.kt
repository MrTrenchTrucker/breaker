package dev.breaker.dictation.gates

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the reset joints that no JVM behaviour test reaches, because they live in the Android application sources
 * and in the view of the ui module: the sign-in host builds the reset host and attaches its switch, the reset host
 * builds the view and the submit handler over the root's session-live state, and the sign-in view declares the
 * switch. Each pin is counted in the stripped source text once. A copy with the pinned text removed must count none,
 * so deleting any of these lines turns this gate red.
 */
internal class ResetJointsSourceGateTest {

    private val signInCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/SignInHostWiring.kt")).code
    private val resetCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/ResetHostWiring.kt")).code
    private val viewCode: String = AppSourceFiles.strip(uiFile("render/AuthHostView.kt")).code

    private val buildPin: String = "resetHostOf(activity, root, closeToHome)"
    private val mountPin: String =
        "SignInHost(activity, root.settingsStore, handler, openScreen, closeToHome, reset?.let { shown -> { shown.open() } })"
    private val switchPin: String =
        "(view as? dev.breaker.dictation.ui.CompleteResetSwitch)?.onCompleteReset = onCompleteReset"
    private val viewPin: String = "createCompleteResetView(activity, settings, handler::submit)"
    private val controlPin: String = "handler.control = view as CompleteResetControl"
    private val handlerPin: String = "ResetSubmitHandler(completer, root.sessionLive, MainLooperPost(), OneShotBackground())"
    private val headerPin: String = "AuthControl, CompleteResetSwitch {"

    private fun uiFile(path: String): String {
        val file = File(AppSourceFiles.moduleRoot.parentFile, "ui/src/main/kotlin/dev/breaker/dictation/ui/$path")
        check(file.isFile) { "ui: the file ui/src/main/kotlin/dev/breaker/dictation/ui/$path is missing" }
        return file.readText(Charsets.UTF_8)
    }

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    private fun assertPinOnce(label: String, code: String, pin: String) {
        assertEquals("$label: the pinned line must appear exactly once", 1, occurrences(code, pin))
        assertEquals(
            "$label: a copy without the pinned line must report the pin missing",
            0,
            occurrences(code.replace(pin, ""), pin),
        )
    }

    @Test
    fun `the sign-in host builds the reset host exactly once`() {
        assertPinOnce("app: the sign-in host", signInCode, buildPin)
    }

    @Test
    fun `the sign-in host passes the reset callback into its construction exactly once`() {
        assertPinOnce("app: the sign-in host", signInCode, mountPin)
    }

    @Test
    fun `the sign-in host sets the reset callback on the sign-in view exactly once`() {
        assertPinOnce("app: the sign-in host", signInCode, switchPin)
    }

    @Test
    fun `the reset host builds the reset view over the submit handler exactly once`() {
        assertPinOnce("app: the reset host", resetCode, viewPin)
    }

    @Test
    fun `the reset host hands the view to the submit handler as its control exactly once`() {
        assertPinOnce("app: the reset host", resetCode, controlPin)
    }

    @Test
    fun `the reset submit handler is built over the root's session-live state exactly once`() {
        assertPinOnce("app: the reset host", resetCode, handlerPin)
    }

    @Test
    fun `the sign-in view keeps the reset switch in its class header exactly once`() {
        assertPinOnce("ui: the sign-in view", viewCode, headerPin)
    }
}
