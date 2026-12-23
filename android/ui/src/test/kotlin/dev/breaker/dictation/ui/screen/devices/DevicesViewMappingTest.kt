package dev.breaker.dictation.ui.screen.devices

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The view answers each control method by calling the handler method of the same name, and it builds
 * each control only under its condition. The view needs a device to be built, so this reads its source,
 * as the change password view check does.
 */
class DevicesViewMappingTest {

    /** The view source, read from this module so the check follows the module and not one machine. */
    private fun viewSource(): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/DevicesHostView.kt")
        assertTrue("the view source was not found at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    /** The text of the function that starts with [signature], up to the line that closes it. */
    private fun bodyOf(text: String, signature: String): String {
        val start = text.indexOf(signature)
        assertTrue("the view declares no $signature", start >= 0)
        val end = text.indexOf("\n    }", start)
        assertTrue("the body of $signature does not close", end >= 0)
        return text.substring(start, end)
    }

    @Test
    fun `a tap on a control goes to the handler tap with its action`() {
        val body = bodyOf(viewSource(), "private fun onIntent(")
        assertTrue("onIntent does not call the handler's tap: $body", body.contains("handler.tap(intent.action)"))
        assertTrue("onIntent does not redraw: $body", body.contains("show()"))
    }

    @Test
    fun `busy calls the handler's busy and redraws`() {
        val body = bodyOf(viewSource(), "override fun busy()")
        assertTrue("busy does not call the handler's busy: $body", body.contains("handler.busy()"))
        assertTrue("busy does not redraw: $body", body.contains("show()"))
    }

    @Test
    fun `doneOne calls the handler's doneOne and redraws`() {
        val body = bodyOf(viewSource(), "override fun doneOne()")
        assertTrue("doneOne does not call the handler's doneOne: $body", body.contains("handler.doneOne()"))
        assertTrue("doneOne does not redraw: $body", body.contains("show()"))
    }

    @Test
    fun `doneOthers calls the handler's doneOthers and redraws`() {
        val body = bodyOf(viewSource(), "override fun doneOthers()")
        assertTrue("doneOthers does not call the handler's doneOthers: $body", body.contains("handler.doneOthers()"))
        assertTrue("doneOthers does not redraw: $body", body.contains("show()"))
    }

    @Test
    fun `failed calls the handler's failed with its line and never the done one line`() {
        val body = bodyOf(viewSource(), "override fun failed(line: String?)")
        assertTrue("failed does not call the handler's failed with the line: $body", body.contains("handler.failed(line)"))
        assertFalse("failed calls the handler's doneOne: $body", body.contains("handler.doneOne()"))
        assertTrue("failed does not redraw: $body", body.contains("show()"))
    }

    @Test
    fun `showDevices sets the rows in the handler and redraws`() {
        val body = bodyOf(viewSource(), "override fun showDevices(")
        assertTrue("showDevices does not set the handler's rows: $body", body.contains("handler.setItems(items)"))
        assertTrue("showDevices does not redraw: $body", body.contains("show()"))
    }

    @Test
    fun `the sign out button is built only on a row that is not this phone`() {
        val body = bodyOf(viewSource(), "private fun rowBox(")
        val test = body.indexOf("if (item.thisPhone)")
        val elseAt = body.indexOf("} else {")
        val signOut = body.indexOf("DevicesNodeIds.rowAction(item.id)")
        assertTrue("rowBox does not test the row of this phone: $body", test >= 0)
        assertTrue("the this phone mark is not in the branch for this phone: $body", body.indexOf("DevicesTexts.THIS_PHONE") in (test + 1) until elseAt)
        assertTrue("the sign out button is not in the other branch: $body", signOut > elseAt && elseAt > test)
    }

    @Test
    fun `the row draws its created line only when createdLineOf gives one`() {
        val body = bodyOf(viewSource(), "private fun rowBox(")
        assertTrue("the row does not take its created line from createdLineOf: $body", body.contains("createdLineOf(item)?.let {"))
        assertTrue("the created line is not drawn under the row id: $body", body.contains("\"\$row.created\""))
    }

    @Test
    fun `each row is drawn under an id made from its device id`() {
        val body = bodyOf(viewSource(), "private fun rowBox(")
        assertTrue("the row id is not made from the device id: $body", body.contains("\"devices.row.\${item.id}\""))
    }

    @Test
    fun `the others button is built only when another row exists`() {
        val body = bodyOf(viewSource(), "private fun screenNodes(")
        val condition = body.indexOf("items.any { !it.thisPhone }")
        val others = body.indexOf("DevicesNodeIds.OTHERS")
        val elseAt = body.indexOf("} else {")
        assertTrue("screenNodes does not test for another row: $body", condition >= 0)
        assertTrue("the others button is not built under that test: $body", condition < others && others < elseAt)
    }

    @Test
    fun `the empty line is built only in the branch with no other row`() {
        val body = bodyOf(viewSource(), "private fun screenNodes(")
        val elseAt = body.indexOf("} else {")
        val empty = body.indexOf("DevicesTexts.EMPTY")
        val hint = body.indexOf("DevicesTexts.HINT")
        assertTrue("the empty line is not in the branch with no other row: $body", elseAt >= 0 && empty > elseAt)
        assertTrue("the hint is not drawn after the list: $body", hint > empty)
    }

    @Test
    fun `the state line is drawn from the handler's current state`() {
        val body = bodyOf(viewSource(), "private fun screenNodes(")
        assertTrue("the state line is not read from the handler: $body", body.contains("handler.current().line()"))
    }
}
