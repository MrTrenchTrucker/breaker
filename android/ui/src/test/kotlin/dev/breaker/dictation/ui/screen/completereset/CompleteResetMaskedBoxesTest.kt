package dev.breaker.dictation.ui.screen.completereset

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The three boxes for the reset code and the two new passwords are masked password boxes. The view
 * needs a device to be built, so this reads its source and checks the line that builds each box.
 */
class CompleteResetMaskedBoxesTest {

    /** The view source, read from this module so the check follows the module and not one machine. */
    private fun viewSource(): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/CompleteResetHostView.kt")
        assertTrue("the view source was not found at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    /** True when [source] builds the box [field] as a masked password box with the caption [label]. */
    private fun isPasswordBox(source: String, field: String, label: String): Boolean =
        source.contains("private val $field = PasswordEntryView(context, theme, CompleteResetTexts.$label)")

    @Test
    fun `the reset code box is a masked password box`() {
        assertTrue("the reset code box is not a password box", isPasswordBox(viewSource(), "codeField", "CODE_LABEL"))
    }

    @Test
    fun `the new password and the repeat boxes are masked password boxes too`() {
        val source = viewSource()
        assertTrue("the new password box is not a password box", isPasswordBox(source, "newField", "NEW_LABEL"))
        assertTrue("the repeat box is not a password box", isPasswordBox(source, "againField", "AGAIN_LABEL"))
    }

    @Test
    fun `the pin fails on a mutant that builds the reset code box as a user name box`() {
        val source = viewSource()
        val mutant = source.replace(
            "private val codeField = PasswordEntryView(context, theme, CompleteResetTexts.CODE_LABEL)",
            "private val codeField = UsernameEntryView(context, theme, CompleteResetTexts.CODE_LABEL)",
        )
        assertNotEquals("the mutant edit did not change the source", source, mutant)
        assertFalse("the pin passed on the mutant", isPasswordBox(mutant, "codeField", "CODE_LABEL"))
    }
}
