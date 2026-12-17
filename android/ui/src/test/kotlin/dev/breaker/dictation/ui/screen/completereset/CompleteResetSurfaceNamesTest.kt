package dev.breaker.dictation.ui.screen.completereset

import dev.breaker.dictation.ui.gate.MODULE_DIR
import dev.breaker.dictation.ui.gate.mainSourceOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CompleteResetSurfaceNamesTest {
    @Test
    fun `the entry file names the control interface and the view builder`() {
        val entry = mainSourceOf("CompleteResetEntry.kt")
        assertTrue(
            "interface CompleteResetControl is not declared in the entry file",
            entry.lines().any { it.startsWith("interface CompleteResetControl") },
        )
        assertTrue(
            "createCompleteResetView is not declared in the entry file",
            entry.lines().any { it.startsWith("fun createCompleteResetView(") },
        )
    }

    @Test
    fun `the switch file names its interface and names no framework type`() {
        val switch = mainSourceOf("CompleteResetSwitch.kt")
        assertTrue(
            "interface CompleteResetSwitch is not declared in the switch file",
            switch.lines().any { it.startsWith("interface CompleteResetSwitch") },
        )
        assertFalse("the switch file names a framework type", switch.contains("android."))
    }

    @Test
    fun `the public surface pins the three declarations by name`() {
        val gate = File(MODULE_DIR, "src/test/kotlin/dev/breaker/dictation/ui/gate/PublicSurfaceGateTest.kt")
        assertTrue("the public surface gate was not found at ${gate.absolutePath}", gate.isFile)
        val text = gate.readText()
        assertTrue("the entry view is not pinned by name", text.contains("COMPLETE_RESET_ENTRY_FILE to SETTLED_COMPLETE_RESET_VIEW"))
        assertTrue("the entry control is not pinned by name", text.contains("COMPLETE_RESET_ENTRY_FILE to SETTLED_COMPLETE_RESET_CONTROL"))
        assertTrue("the switch is not pinned by name", text.contains("COMPLETE_RESET_SWITCH_FILE to SETTLED_COMPLETE_RESET_SWITCH"))
    }
}
