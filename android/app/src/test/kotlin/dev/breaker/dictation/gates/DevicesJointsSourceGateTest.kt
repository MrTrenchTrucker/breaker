package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the devices host joints that no JVM behaviour test reaches, because they live in the Android application
 * sources: the host builds the devices view with the handler's two sign-out calls, keeps the view as the handler's
 * control, shows the view, and lists the devices only after the view is shown. The launcher hand-off and the activity
 * mount are pinned by the devices row pin test and are not repeated here. Each pin is counted in the code of its file,
 * with comments and literal text blanked. Each control removes the pinned text from a copy of the source and requires
 * the pin to find nothing in that copy.
 */
internal class DevicesJointsSourceGateTest {

    private val hostCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/DevicesHostWiring.kt")).code

    private val viewPin: String = "createDevicesView(activity, settings, handler::signOut, handler::signOutOthers)"
    private val controlPin: String = "handler.control = view as DevicesControl"
    private val showPin: String = "activity.setContentView(view)"
    private val listPin: String = "handler.load()"

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    private fun placeOf(code: String, pin: String): Int = code.indexOf(pin)

    @Test
    fun `app the host builds the devices view with the handler's two sign-out calls exactly once`() {
        assertEquals(
            "app: the host must build the devices view with the handler's sign-out calls exactly once",
            1,
            occurrences(hostCode, viewPin),
        )
    }

    @Test
    fun `app the host keeps the devices view as the handler's control exactly once`() {
        assertEquals(
            "app: the host must keep the devices view as the handler's control exactly once",
            1,
            occurrences(hostCode, controlPin),
        )
    }

    @Test
    fun `app the host shows the devices view exactly once`() {
        assertEquals(
            "app: the host must show the devices view exactly once",
            1,
            occurrences(hostCode, showPin),
        )
    }

    @Test
    fun `app the host lists the devices exactly once and only after the view is shown`() {
        assertEquals(
            "app: the host must list the devices exactly once",
            1,
            occurrences(hostCode, listPin),
        )
        assertTrue(
            "app: the host must list the devices after the view is shown",
            placeOf(hostCode, showPin) < placeOf(hostCode, listPin),
        )
    }

    @Test
    fun `app a copy of the host without the view call reports the pin missing`() {
        val mutant = hostCode.replace(viewPin, "")
        assertEquals(
            "app: the copy without the view call must report the pin missing",
            0,
            occurrences(mutant, viewPin),
        )
    }

    @Test
    fun `app a copy of the host without the control hand-off reports the pin missing`() {
        val mutant = hostCode.replace(controlPin, "")
        assertEquals(
            "app: the copy without the control hand-off must report the pin missing",
            0,
            occurrences(mutant, controlPin),
        )
    }

    @Test
    fun `app a copy of the host without the show call reports the pin missing`() {
        val mutant = hostCode.replace(showPin, "")
        assertEquals(
            "app: the copy without the show call must report the pin missing",
            0,
            occurrences(mutant, showPin),
        )
    }

    @Test
    fun `app a copy of the host without the list call reports the pin missing`() {
        val mutant = hostCode.replace(listPin, "")
        assertEquals(
            "app: the copy without the list call must report the pin missing",
            0,
            occurrences(mutant, listPin),
        )
    }

    @Test
    fun `app a copy of the host that lists before the view is shown is refused by the order pin`() {
        val mutant = hostCode.replace(listPin, "").replace(showPin, listPin + "\n" + showPin)
        assertEquals(
            "app: the copy that lists first must still hold the list call once",
            1,
            occurrences(mutant, listPin),
        )
        assertFalse(
            "app: the copy that lists before the show must be refused by the order pin",
            placeOf(mutant, showPin) < placeOf(mutant, listPin),
        )
    }
}
