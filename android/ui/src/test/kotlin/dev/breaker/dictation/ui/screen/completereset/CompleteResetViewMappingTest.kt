package dev.breaker.dictation.ui.screen.completereset

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The view answers each control method by calling the handler method of the same name, so each answer
 * draws its own state. The view needs a device to be built, so this reads its source, as the change
 * password check does.
 */
class CompleteResetViewMappingTest {

    /** The view source, read from this module so the check follows the module and not one machine. */
    private fun viewSource(): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/CompleteResetHostView.kt")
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
    fun `the view answers a refresh with the handler's own refresh`() {
        val body = bodyOf(viewSource(), "override fun refresh()")
        assertTrue("refresh does not call the handler's refresh: $body", body.contains("handler.refresh()"))
        assertTrue("refresh does not redraw: $body", body.contains("show(drawn)"))
    }

    @Test
    fun `the view answers a busy reset with the handler's own busy`() {
        val body = bodyOf(viewSource(), "override fun busy()")
        assertTrue("busy does not call the handler's busy: $body", body.contains("handler.busy()"))
        assertFalse("busy calls the handler's done: $body", body.contains("handler.done()"))
        assertTrue("busy does not redraw: $body", body.contains("show(drawn)"))
    }

    @Test
    fun `the view answers a finished reset with the handler's own done`() {
        val body = bodyOf(viewSource(), "override fun done()")
        assertTrue("done does not call the handler's done: $body", body.contains("handler.done()"))
        assertFalse("done calls the handler's busy: $body", body.contains("handler.busy()"))
        assertTrue("done does not redraw: $body", body.contains("show(drawn)"))
    }

    @Test
    fun `the view answers a failure with the handler's own failed and the line it was given`() {
        val body = bodyOf(viewSource(), "override fun failed(line: String?)")
        assertTrue("failed does not call the handler's failed with the line: $body", body.contains("handler.failed(line)"))
        assertTrue("failed does not redraw: $body", body.contains("show(drawn)"))
    }
}
