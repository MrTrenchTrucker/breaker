package dev.breaker.dictation.ui.render

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pins for the parts the JVM cannot run (the host view and the press binds). They read the code only, with comments
 * removed, and the body of the named function. The behaviour of the commit and the carry is tested in PressCommitBehaviourTest.
 */
class PressCarryPinTest {

    private fun code(name: String): String = pinCodeOnly("src/main/kotlin/dev/breaker/dictation/ui/render/$name")

    @Test
    fun `every press goes through the commit before it is handled`() {
        val onIntent = pinFlat(pinBodyOf(code("SettingsHostView.kt"), "private fun onIntent("))
        assertTrue("the press is committed first in code: $onIntent", onIntent.contains("press.beforePress(intent)"))
    }

    @Test
    fun `the rebuild is bracketed by the carry`() {
        val show = pinFlat(pinBodyOf(code("SettingsHostView.kt"), "internal fun show("))
        assertTrue("the carry is read before the rebuild", show.contains("press.beforeRebuild()"))
        assertTrue("the carry is put back after the rebuild", show.contains("press.afterRebuild()"))
    }

    @Test
    fun `an Add press carries the text of the row that has focus`() {
        assertTrue(
            "pressIntent carries the typed text and its row",
            pinFlat(pinBodyOf(code("TextEntryView.kt"), "fun pressIntent(")).contains("intent.copy(typed = field.text.toString(), typedRow = row)"),
        )
    }
}
