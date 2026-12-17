package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The source pins for the devices hand-off: the launcher sets its callback on the settings view it builds, and the
 * activity mounts the devices host once and passes its open action once. The pins read the source text; each has a
 * mutant that the pin must refuse.
 */
class DevicesRowPinTest {

    private val setter = Regex(
        """\.also\s*\{\s*\(\s*it\s+as\?\s+dev\.breaker\.dictation\.ui\.DevicesRow\s*\)\s*\?\.\s*onDevices\s*=\s*onDevices\s*\}""",
    )

    private val mountLine = Regex(
        """val\s+devices\s*=\s*mountDevicesHost\s*\(\s*this\s*,\s*app\.compositionRoot\s*,\s*::openSettings\s*,\s*::closeSettings\s*\)""",
    )

    private val devicesArgument = Regex(
        """onDevices\s*=\s*devices\s*\?\.\s*let\s*\{\s*host\s*->\s*\{\s*host\.open\(\)\s*\}\s*\}""",
    )

    private val launcher: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/host/LauncherEntry.kt")

    private val activity: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")

    @Test
    fun `the launcher sets the devices callback on the settings view it builds`() {
        assertTrue("app: the launcher does not hand onDevices to the settings view", setter.containsMatchIn(launcher))
    }

    @Test
    fun `a launcher with the devices hand-off removed is refused`() {
        val removed = setter.replace(launcher, "")
        assertTrue("app: the removal did not change the launcher text", removed != launcher)
        assertFalse("app: the pin accepted a launcher with no devices hand-off", setter.containsMatchIn(removed))
    }

    @Test
    fun `the activity mounts the devices host exactly once`() {
        assertEquals("app: the activity must mount the devices host once", 1, mountLine.findAll(activity).count())
    }

    @Test
    fun `an activity with the devices mount removed is refused`() {
        val removed = mountLine.replace(activity, "")
        assertTrue("app: the removal did not change the activity text", removed != activity)
        assertEquals("app: the pin accepted an activity with no devices mount", 0, mountLine.findAll(removed).count())
    }

    @Test
    fun `the activity passes the devices open action to the settings view exactly once`() {
        assertEquals("app: the activity must pass onDevices once", 1, devicesArgument.findAll(activity).count())
    }

    @Test
    fun `an activity with the devices argument removed is refused`() {
        val removed = devicesArgument.replace(activity, "")
        assertTrue("app: the removal did not change the activity text", removed != activity)
        assertEquals("app: the pin accepted an activity with no onDevices argument", 0, devicesArgument.findAll(removed).count())
    }
}
