package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.gate.MODULE_DIR
import dev.breaker.dictation.ui.gate.mainSourceOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DevicesSurfaceNamesTest {
    @Test
    fun `the entry file names the device item, the control interface and the view builder`() {
        val entry = mainSourceOf("DevicesEntry.kt")
        assertTrue(
            "data class DeviceItem is not declared in the entry file",
            entry.lines().any { it.startsWith("data class DeviceItem(") },
        )
        assertTrue(
            "interface DevicesControl is not declared in the entry file",
            entry.lines().any { it.startsWith("interface DevicesControl") },
        )
        assertTrue(
            "createDevicesView is not declared in the entry file",
            entry.lines().any { it.startsWith("fun createDevicesView(") },
        )
    }

    @Test
    fun `the row file names its interface and names no framework type`() {
        val row = mainSourceOf("DevicesRow.kt")
        assertTrue(
            "interface DevicesRow is not declared in the row file",
            row.lines().any { it.startsWith("interface DevicesRow") },
        )
        assertFalse("the row file names a framework type", row.contains("android."))
    }

    @Test
    fun `the public surface pins the four declarations by name`() {
        val gate = File(MODULE_DIR, "src/test/kotlin/dev/breaker/dictation/ui/gate/PublicSurfaceGateTest.kt")
        assertTrue("the public surface gate was not found at ${gate.absolutePath}", gate.isFile)
        val text = gate.readText()
        assertTrue("the device item is not pinned by name", text.contains("DEVICES_ENTRY_FILE to SETTLED_DEVICE_ITEM"))
        assertTrue("the entry view is not pinned by name", text.contains("DEVICES_ENTRY_FILE to SETTLED_DEVICES_VIEW"))
        assertTrue("the entry control is not pinned by name", text.contains("DEVICES_ENTRY_FILE to SETTLED_DEVICES_CONTROL"))
        assertTrue("the row is not pinned by name", text.contains("DEVICES_ROW_FILE to SETTLED_DEVICES_ROW"))
    }
}
