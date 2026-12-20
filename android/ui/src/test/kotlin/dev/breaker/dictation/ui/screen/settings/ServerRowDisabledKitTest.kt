package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The role kit and the enabled state of each server row control, so a disabled button keeps the role it is
 * drawn in: Remove keeps the danger kit and Move keeps the raised kit whether it is enabled or not.
 */
internal class ServerRowDisabledKitTest {

    @Test
    fun `a disabled remove button keeps the danger kit`() {
        val lone = serverRowControls(index = 0, rowCount = 1, storedCount = 1).children.filterIsInstance<Action>()
        val remove = lone[0]
        assertFalse("remove is not pressable with one row", remove.enabled)
        assertEquals("a disabled remove keeps the danger role", KitLook.DANGER, remove.kit)
    }

    @Test
    fun `a disabled move button keeps the raised kit and an enabled one does too`() {
        val two = serverRowControls(index = 0, rowCount = 2, storedCount = 2).children.filterIsInstance<Action>()
        val up = two[1]
        val down = two[2]
        assertFalse("move up is not pressable on row 1", up.enabled)
        assertEquals("a disabled move up keeps the raised role", KitLook.RAISED, up.kit)
        assertTrue("move down is pressable above the last row", down.enabled)
        assertEquals("an enabled move down keeps the raised role", KitLook.RAISED, down.kit)
    }

    @Test
    fun `an enabled remove button keeps the danger kit`() {
        val two = serverRowControls(index = 0, rowCount = 2, storedCount = 2).children.filterIsInstance<Action>()
        assertTrue("remove is pressable with two rows", two[0].enabled)
        assertEquals("an enabled remove keeps the danger role", KitLook.DANGER, two[0].kit)
    }
}
