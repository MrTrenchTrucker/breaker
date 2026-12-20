package dev.breaker.dictation.ui.controls

import dev.breaker.dictation.ui.theme.Theme
import dev.breaker.dictation.ui.theme.Themes
import dev.breaker.shared.tokens.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The faded role colours of a disabled button: the colour keeps its rgb and takes the disabled share as its
 * alpha, in both themes; the enabled colour keeps its full alpha and is not changed by the fade.
 */
class DisabledRoleFadeTest {

    private val light: Theme = Themes.of(ThemeMode.LIGHT)
    private val dark: Theme = Themes.of(ThemeMode.DARK)

    private val ROLE_PARTS = listOf(ControlPart.FACE, ControlPart.FACE_DANGER, ControlPart.OUTLINE_ACCENT)

    @Test
    fun `a faded role colour keeps its rgb and takes the disabled share as its alpha`() {
        for (theme in listOf(light, dark)) {
            for (part in ROLE_PARTS) {
                val full = ControlsPalette.partColor(part, theme)
                val faded = ControlsPalette.partColor(part, theme, faded = true)
                assertEquals("controls: $part keeps its rgb when faded", full and 0xFFFFFF, faded and 0xFFFFFF)
                assertEquals("controls: $part takes the disabled share", ControlsFactors.DISABLED_ALPHA, faded ushr 24)
            }
        }
    }

    /** A failure names the fade strength: at full alpha a disabled button shows no fade, below the floor its role colour is too faint to read. */
    @Test
    fun `the disabled share is visibly faded and keeps the role colour readable`() {
        assertTrue(
            "controls: DISABLED_ALPHA must be below 0xFF, or a disabled button shows no fade",
            ControlsFactors.DISABLED_ALPHA < 0xFF,
        )
        assertTrue(
            "controls: DISABLED_ALPHA must be at least 0x40, or a disabled role colour is too faint to read",
            ControlsFactors.DISABLED_ALPHA >= 0x40,
        )
    }

    @Test
    fun `an enabled role colour is drawn at full opacity and the fade leaves it alone`() {
        for (theme in listOf(light, dark)) {
            for (part in ROLE_PARTS) {
                assertEquals("controls: $part is opaque when enabled", 0xFF, ControlsPalette.partColor(part, theme) ushr 24)
                assertEquals(
                    "controls: $part is the same without the fade flag",
                    ControlsPalette.partColor(part, theme),
                    ControlsPalette.partColor(part, theme, faded = false),
                )
            }
        }
    }

    @Test
    fun `a faded danger colour is not the muted outline colour`() {
        for (theme in listOf(light, dark)) {
            assertNotEquals(
                "controls: the faded danger is the danger hue, not the muted outline",
                ControlsPalette.partColor(ControlPart.OUTLINE, theme) and 0xFFFFFF,
                ControlsPalette.partColor(ControlPart.FACE_DANGER, theme, faded = true) and 0xFFFFFF,
            )
        }
    }
}
