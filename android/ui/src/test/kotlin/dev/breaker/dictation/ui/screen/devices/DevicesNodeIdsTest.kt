package dev.breaker.dictation.ui.screen.devices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DevicesNodeIdsTest {

    @Test
    fun `a row action reads back to its device id`() {
        for (id in listOf(1L, 2L, 42L, 1234567L)) {
            assertEquals(id, DevicesNodeIds.idOf(DevicesNodeIds.rowAction(id)))
        }
    }

    @Test
    fun `a row action is written with the device id after the settled prefix`() {
        assertEquals("devices.signout.7", DevicesNodeIds.rowAction(7L))
        assertEquals("devices.signout.others", DevicesNodeIds.OTHERS)
    }

    @Test
    fun `negative and huge device ids read back to themselves`() {
        assertEquals(-5L, DevicesNodeIds.idOf(DevicesNodeIds.rowAction(-5L)))
        assertEquals(Long.MAX_VALUE, DevicesNodeIds.idOf(DevicesNodeIds.rowAction(Long.MAX_VALUE)))
        assertEquals(Long.MIN_VALUE, DevicesNodeIds.idOf(DevicesNodeIds.rowAction(Long.MIN_VALUE)))
    }

    @Test
    fun `junk reads back to null`() {
        val junk = listOf(
            "",
            "devices.signout.",
            "devices.signout.abc",
            "devices.signout.5x",
            "devices.signout.+5",
            "devices.signout.007",
            "devices.signout.-0",
            "devices.signout. 5",
            "devices.signout.5.",
            " devices.signout.5",
            "signout.5",
            "devices.signout.9223372036854775808",
        )
        for (text in junk) {
            assertNull(text, DevicesNodeIds.idOf(text))
        }
    }

    @Test
    fun `the others action reads back to null`() {
        assertNull(DevicesNodeIds.idOf(DevicesNodeIds.OTHERS))
    }
}
