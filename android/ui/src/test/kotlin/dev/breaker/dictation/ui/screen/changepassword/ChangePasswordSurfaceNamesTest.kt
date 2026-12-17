package dev.breaker.dictation.ui.screen.changepassword

import dev.breaker.dictation.ui.gate.MODULE_DIR
import dev.breaker.dictation.ui.gate.mainSourceOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChangePasswordSurfaceNamesTest {
    @Test
    fun `the entry file names the control interface and the view builder`() {
        val entry = mainSourceOf("ChangePasswordEntry.kt")
        assertTrue("interface ChangePasswordControl is not named in the entry file", entry.contains("interface ChangePasswordControl"))
        assertTrue("createChangePasswordView is not named in the entry file", entry.contains("fun createChangePasswordView("))
    }

    @Test
    fun `the row file names its interface and names no framework type`() {
        val row = mainSourceOf("ChangePasswordRow.kt")
        assertTrue("interface ChangePasswordRow is not named in the row file", row.contains("interface ChangePasswordRow"))
        assertFalse("the row file names a framework type", row.contains("android."))
    }

    @Test
    fun `the public surface pins both entry declarations and the row by name`() {
        val gate = File(MODULE_DIR, "src/test/kotlin/dev/breaker/dictation/ui/gate/PublicSurfaceGateTest.kt")
        assertTrue("the public surface gate was not found at ${gate.absolutePath}", gate.isFile)
        val text = gate.readText()
        assertTrue("the entry view is not pinned by name", text.contains("CHANGE_PASSWORD_ENTRY_FILE to SETTLED_CHANGE_PASSWORD_VIEW"))
        assertTrue("the entry control is not pinned by name", text.contains("CHANGE_PASSWORD_ENTRY_FILE to SETTLED_CHANGE_PASSWORD_CONTROL"))
        assertTrue("the row is not pinned by name", text.contains("CHANGE_PASSWORD_ROW_FILE to SETTLED_CHANGE_PASSWORD_ROW"))
    }
}
