package dev.breaker.dictation.ui.screen.changepassword

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The view answers each control method by calling the handler method of the same name, so each answer
 * draws its own state. The view needs a device to be built, so this reads its source, as the auth
 * ownership check does.
 */
class ChangePasswordViewMappingTest {

    /** The view source, read from this module so the check follows the module and not one machine. */
    private fun viewSource(): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/ChangePasswordHostView.kt")
        assertTrue("the view source was not found at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    /** The text of the override that starts with [signature], up to the line that closes it. */
    private fun bodyOf(text: String, signature: String): String {
        val start = text.indexOf(signature)
        assertTrue("the view declares no $signature", start >= 0)
        val end = text.indexOf("\n    }", start)
        assertTrue("the body of $signature does not close", end >= 0)
        return text.substring(start, end)
    }

    @Test
    fun `the view answers a wrong current password with the handler's own wrongCurrent`() {
        val body = bodyOf(viewSource(), "override fun wrongCurrent()")
        assertTrue("wrongCurrent does not call the handler's wrongCurrent: $body", body.contains("handler.wrongCurrent()"))
        assertFalse("wrongCurrent calls the handler's signInAgain: $body", body.contains("handler.signInAgain()"))
        assertTrue("wrongCurrent does not redraw: $body", body.contains("show(drawn)"))
    }

    @Test
    fun `the view answers a missing session with the handler's own signInAgain`() {
        val body = bodyOf(viewSource(), "override fun signInAgain()")
        assertTrue("signInAgain does not call the handler's signInAgain: $body", body.contains("handler.signInAgain()"))
        assertFalse("signInAgain calls the handler's wrongCurrent: $body", body.contains("handler.wrongCurrent()"))
        assertTrue("signInAgain does not redraw: $body", body.contains("show(drawn)"))
    }
}
