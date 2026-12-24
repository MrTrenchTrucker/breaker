package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ThemeMode
import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The signs of the system bars (clock, battery, buttons) follow the app's own theme: dark on the light window
 * colour and light on the dark one, also when the phone's setting differs. The decision runs here; that the
 * window takes it is read in the source, because no JVM test can build a window.
 */
internal class BarSignsTest {
    private val source: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/AndroidInsets.kt")

    /** A failure means the clock and the battery cannot be seen on the light ground, or not on the dark one. */
    @Test
    fun `the signs follow the app's theme where the window is drawn under the bars`() {
        for (sdk in listOf(35, 36)) {
            for (night in listOf(false, true)) {
                assertEquals("app: light theme, phone night $night, SDK $sdk", true, darkBarSignsFor(ThemeMode.LIGHT, night, sdk))
                assertEquals("app: dark theme, phone night $night, SDK $sdk", false, darkBarSignsFor(ThemeMode.DARK, night, sdk))
                assertEquals("app: the phone's theme, phone night $night, SDK $sdk", !night, darkBarSignsFor(ThemeMode.SYSTEM, night, sdk))
            }
        }
    }

    /** A failure means dark signs could be drawn on a bar whose own ground does not follow the theme. */
    @Test
    fun `the signs are left alone where the bars have a ground of their own`() {
        for (sdk in 30..34) {
            for (mode in ThemeMode.values()) {
                for (night in listOf(false, true)) {
                    assertEquals("app: $mode, phone night $night, SDK $sdk", null, darkBarSignsFor(mode, night, sdk))
                }
            }
        }
    }

    private fun flat(text: String): String = text.replace(Regex("""\s+"""), "")

    /** What the painting of the window in [text] lacks to have the signs follow the theme. */
    private fun problems(text: String): List<String> {
        val body = flat(AppSourceFiles.strip(text).code)
            .substringAfter("internalfunpaintWindowBackground(", "").substringBefore("internalfunrepaintOnThemeChange(", "")
        val both = "valbars=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARSorWindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS"
        return listOfNotNull(
            "the decision".takeUnless { "valdark=darkBarSignsFor(mode,night,Build.VERSION.SDK_INT)?:return" in body },
            "both bars".takeUnless { both in body },
            "the call".takeUnless { "activity.window.decorView.windowInsetsController?.setSystemBarsAppearance(if(dark)barselse0,bars)" in body },
        )
    }

    /** [source] with [old] made into [new]; fails when [old] is not there exactly once. */
    private fun edited(old: String, new: String): String {
        assertEquals("app: the text to change is not there exactly once: $old", 2, source.split(old).size)
        return source.replace(old, new)
    }

    /** A failure means the window is painted, at the start or on a new theme, and the signs do not follow. */
    @Test
    fun `painting the window sets the signs of both bars both ways`() {
        assertTrue("app: the painting of the window was not found", "fun paintWindowBackground(" in source)
        assertEquals("app: the real source", emptyList<String>(), problems(source))
        val call = "    activity.window.decorView.windowInsetsController?.setSystemBarsAppearance(if (dark) bars else 0, bars)\n"
        assertEquals("app: the call left out", listOf("the call"), problems(edited(call, "")))
        assertEquals("app: always dark signs", listOf("the call"), problems(edited("if (dark) bars else 0, bars", "bars, bars")))
        assertEquals("app: always light signs", listOf("the call"), problems(edited("if (dark) bars else 0, bars", "0, bars")))
        val statusOnly = edited(" or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS", "")
        assertEquals("app: the bottom bar left out", listOf("both bars"), problems(statusOnly))
    }
}
