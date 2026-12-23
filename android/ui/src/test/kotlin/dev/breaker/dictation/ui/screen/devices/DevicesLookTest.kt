package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.controls.ControlTexts
import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.BackArrow
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.titleBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The look of the Devices screen: the title bar the other screens have, with its way back, the
 * danger look on every button, and the gaps. The head and the button are checked as nodes. The view
 * needs a device to be built, so what it does with them is checked on its source.
 */
class DevicesLookTest {

    /** The code of the view, with comments and literals out and every run of white space as one space. */
    private val view: String =
        withoutCommentsAndStrings(mainSourceOf("render/DevicesHostView.kt")).replace(Regex("""\s+"""), " ")

    /** The part of [view] from [start] up to [end]. */
    private fun part(start: String, end: String): String {
        val from = view.indexOf(start)
        assertTrue("the view has no $start", from >= 0)
        val to = view.indexOf(end, from)
        assertTrue("the view has no $end after $start", to > from)
        return view.substring(from, to)
    }

    /** Asserts that [parts] stand in [text] in this order. */
    private fun assertInOrder(text: String, vararg parts: String) {
        var from = 0
        for (wanted in parts) {
            val at = text.indexOf(wanted, from)
            assertTrue("not found in its place: $wanted in $text", at >= 0)
            from = at + wanted.length
        }
    }

    @Test
    fun `the head is the shared title bar and the gap under it`() {
        assertEquals(
            titleBar("devices", DevicesTexts.TITLE) + Spacer("devices.gap.head", Space.L),
            devicesHead(),
        )
    }

    @Test
    fun `the title bar holds the named back arrow and then the title`() {
        val bar = devicesHead().first() as Box
        assertEquals(listOf("devices.back", "devices.title"), bar.children.map { it.id })
        val arrow = bar.children.first() as BackArrow
        assertEquals(ScreenIntent.Back, arrow.intent)
        assertEquals(ControlTexts.BACK_ARROW, arrow.description)
    }

    @Test
    fun `a sign out button has the danger look and reports its own id`() {
        assertEquals(
            Action(
                "devices.signout.7", DevicesTexts.SIGN_OUT, emphasis = Emphasis.DESTRUCTIVE,
                intent = ScreenIntent.Setup("devices.signout.7"), kit = KitLook.DANGER,
            ),
            signOutButton(DevicesNodeIds.rowAction(7L), DevicesTexts.SIGN_OUT),
        )
    }

    @Test
    fun `the view builds each of its buttons with the sign out look`() {
        assertTrue("the row button", view.contains("add(signOutButton(DevicesNodeIds.rowAction(item.id), DevicesTexts.SIGN_OUT))"))
        assertTrue("the button under the list", view.contains("add(signOutButton(DevicesNodeIds.OTHERS, DevicesTexts.SIGN_OUT_OTHERS))"))
        assertFalse("the view builds a button of its own", Regex("""\bAction\(""").containsMatchIn(view))
    }

    @Test
    fun `the view draws the head first and keeps the rows, the button and the hint apart`() {
        assertInOrder(
            part("private fun screenNodes(", "private fun rowBox("),
            "buildList<Node> { addAll(devicesHead()) items.forEach { add(rowBox(it)) add(Spacer(",
            ", Space.L)) }",
            "add(signOutButton(DevicesNodeIds.OTHERS, DevicesTexts.SIGN_OUT_OTHERS)) add(Spacer(DevicesNodeIds.GAP_HINT, Space.L)) } else {",
            "DevicesTexts.EMPTY",
            "DevicesTexts.HINT",
            "handler.current().line()",
        )
    }

    @Test
    fun `the row keeps its button apart from its lines`() {
        assertInOrder(
            part("private fun rowBox(", "private fun onIntent("),
            "DevicesTexts.THIS_PHONE",
            "} else { add(Spacer(",
            ", Space.S)) add(signOutButton(",
        )
    }

    @Test
    fun `the back arrow goes to the activity before the handler is asked`() {
        assertTrue(
            "the view does not hand Back to the activity first",
            view.contains(
                "private fun onIntent(intent: ScreenIntent) { if (intent == ScreenIntent.Back) { " +
                    "(context as? Activity)?.onBackPressed() return } if (intent is ScreenIntent.Setup) handler.tap(intent.action) show() }",
            ),
        )
    }

    @Test
    fun `the view opens its padding for the full-width rule`() {
        assertInOrder(part("init {", "private fun show("), "addView(holder,", "openForBleed()", "show()")
    }
}
