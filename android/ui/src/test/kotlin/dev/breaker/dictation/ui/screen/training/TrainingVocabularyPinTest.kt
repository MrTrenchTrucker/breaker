package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.settings.themeBlock
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The looks of the training screens are looks the existing screens already draw. The allowed looks
 * are read from the trees Settings, Home, History and About draw, so no list of looks is typed here.
 * The slots and spaces of the training screens are checked against Settings and Home only; every
 * other kind of look is checked against all four existing screens. Each broken sample is a tree the same check must report, and the real Settings tree must pass.
 */
class TrainingVocabularyPinTest {

    private val baseline: ScreenVocabulary by lazy { existingVocabulary() }
    private val settingsAndHome: ScreenVocabulary by lazy { settingsAndHomeVocabulary() }

    /** The sets of [screen] holding looks the existing screens do not hold, each with those looks; empty when there are none. */
    private fun newLooksOf(screen: Screen): Map<String, Set<String>> =
        vocabularyOf(screen).newTokens(baseline).filterValues { it.isNotEmpty() }

    private fun screenWith(node: Node): Screen = Screen(id = "broken", title = "Broken", nodes = listOf(node))

    @Test
    fun `every training state uses only looks the existing screens use`() {
        val screens = allTrainingScreens()
        assertTrue("no training state was rendered", screens.isNotEmpty())
        val found = screens.mapIndexedNotNull { index, screen ->
            newLooksOf(screen).takeIf { it.isNotEmpty() }?.let { "training screen $index: $it" }
        }
        assertEquals("looks the training screens use and no existing screen uses: $found", emptyList<String>(), found)
    }

    @Test
    fun `the existing screens hold every look the training screens reuse`() {
        for (look in listOf("OUTLINED", "RAISED", "DANGER", "TEXT")) {
            assertTrue("kit $look is in no existing screen: ${baseline.kits}", look in baseline.kits)
        }
        assertTrue("TrimStripe is in no existing screen: ${baseline.kinds}", "TrimStripe" in baseline.kinds)
        assertTrue("BottomStripes(plain) is in no existing screen: ${baseline.kinds}", "BottomStripes(plain)" in baseline.kinds)
        assertTrue("Rule(ACCENT) is in no existing screen: ${baseline.kinds}", "Rule(ACCENT)" in baseline.kinds)
        assertTrue("SURFACE is in no existing screen: ${baseline.slots}", "SURFACE" in baseline.slots)
        assertTrue("XL is in no existing spacer: ${baseline.spacerSizes}", "XL" in baseline.spacerSizes)
        val sets = listOf(
            "kinds" to baseline.kinds,
            "slots" to baseline.slots,
            "spaces" to baseline.spaces,
            "roles" to baseline.roles,
            "kits" to baseline.kits,
            "emphases" to baseline.emphases,
            "aligns" to baseline.aligns,
        )
        for ((name, values) in sets) {
            assertFalse("the existing screens name no $name at all", values.isEmpty())
        }
    }

    @Test
    fun `the training screens name no space or slot that the settings and home screens do not name`() {
        val used = allTrainingScreens().map { vocabularyOf(it) }.reduce { a, b -> a.union(b) }
        assertTrue("no training slot was read", used.slots.isNotEmpty())
        assertEquals(
            "slots the training screens name and settings and home do not: ",
            emptySet<String>(),
            used.slots - settingsAndHome.slots,
        )
        assertEquals(
            "spaces the training screens name and settings and home do not: ",
            emptySet<String>(),
            used.spaces - settingsAndHome.spaces,
        )
    }

    @Test
    fun `a tree with a warning slot is refused by the same check`() {
        val broken = screenWith(Label(id = "broken.label", text = "Warn", role = TypeRole.BODY, color = PaletteSlot.STATE_WARNING))
        val refused = newLooksOf(broken)
        assertTrue("the warning slot was not refused: $refused", refused["slots"]?.contains("STATE_WARNING") == true)
    }

    @Test
    fun `a tree with the neutral kit look is refused by the same check`() {
        val broken = screenWith(Action(id = "broken.action", text = "Go", intent = ScreenIntent.Back, kit = KitLook.NEUTRAL))
        val refused = newLooksOf(broken)
        assertTrue("the neutral kit look was not refused: $refused", refused["kits"]?.contains("NEUTRAL") == true)
    }

    @Test
    fun `a tree with a spacer size no existing screen uses is refused by the same check`() {
        assertFalse("XS is a spacer size of an existing screen, so it cannot be the unused sample", "XS" in baseline.spacerSizes)
        val broken = screenWith(Spacer(id = "broken.gap", size = Space.XS))
        val refused = newLooksOf(broken)
        assertTrue("the unused spacer size was not refused: $refused", refused["spacerSizes"]?.contains("XS") == true)
    }

    @Test
    fun `the real settings tree and a block built like the theme block are accepted`() {
        val settings = catSettings(NONDEFAULT.copy(wakeListening = true), trainingRow = TrainingControl.ROW_STANDARD)
        assertEquals("the real settings tree was refused", emptyMap<String, Set<String>>(), newLooksOf(settings))
        val theme = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)
        assertEquals(
            "a block built like the theme block was refused",
            emptyMap<String, Set<String>>(),
            newLooksOf(screenWith(themeBlock(theme))),
        )
    }
}
