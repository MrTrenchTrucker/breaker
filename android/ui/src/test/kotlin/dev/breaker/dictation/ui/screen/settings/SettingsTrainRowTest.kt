package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.screen.training.TrainingTexts
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Settings training row: hidden it adds nothing, shown it sits under the Voice control switch,
 * says which model is in use, and opens the training pages. Locked it keeps its place with the open
 * button unavailable and the sign-in line, so the row is there to find on a phone that cannot open
 * the training pages.
 */
class SettingsTrainRowTest {

    private fun themeOf(): ThemeState = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    private fun render(settings: AppSettings = NONDEFAULT, row: Int? = null): Screen =
        if (row == null) SettingsScreen().render(settings, themeOf(), null)
        else SettingsScreen().render(settings, themeOf(), null, trainingRow = row)

    private fun flat(s: Screen): List<Node> = s.nodes.flatMap { it.flatten() }

    private fun ids(s: Screen): List<String> = flat(s).map { it.id }

    /** What follows the Voice control switch while Voice control is on and the training row is drawn. */
    private val TRAIN_TAIL = listOf(
        VoiceRowIds.HAIRLINE_LISTENS,
        VoiceRowIds.LISTENS_ROW,
        VoiceRowIds.HAIRLINE_SENSITIVITY,
        VoiceRowIds.SENSITIVITY_ROW,
        SettingsIds.HAIRLINE_TRAIN,
        SettingsIds.TRAIN_ROW,
    )

    @Test
    fun aHiddenRowLeavesTheTreeExactlyAsItIsWithoutTheArgument() {
        val without = SettingsScreen().render(NONDEFAULT, themeOf(), null)
        val hidden = render(row = TrainingControl.ROW_HIDDEN)
        assertEquals(without, hidden)
        assertFalse(ids(hidden).contains(SettingsIds.HAIRLINE_TRAIN))
        assertFalse(ids(hidden).contains(SettingsIds.TRAIN_ROW))
    }

    @Test
    fun aStandardRowShowsTheHairlineTheRowAndTheStandardLine() {
        val nodes = trainRow(TrainingControl.ROW_STANDARD, voiceOn = true)
        assertEquals(2, nodes.size)
        assertEquals(TrimStripe(SettingsIds.HAIRLINE_TRAIN), nodes[0])
        val row = nodes[1] as Box
        assertEquals(SettingsIds.TRAIN_ROW, row.id)
        assertEquals(listOf(SettingsTrainIds.OPEN, SettingsTrainIds.HELP, SettingsTrainIds.USING), row.children.map { it.id })
        assertEquals(TrainingTexts.SETTINGS_HELP, (row.children[1] as Label).text)
        assertEquals("Using: the standard phrases", (row.children[2] as Label).text)
        assertEquals(TrainingTexts.USING_STANDARD, (row.children[2] as Label).text)
        assertTrue(ids(render(row = TrainingControl.ROW_STANDARD)).containsAll(listOf(SettingsIds.HAIRLINE_TRAIN, SettingsIds.TRAIN_ROW)))
    }

    @Test
    fun aTrainedRowShowsTheTrainedLineInstead() {
        val row = trainRow(TrainingControl.ROW_TRAINED, voiceOn = true)[1] as Box
        val using = row.children[2] as Label
        assertEquals(TrainingTexts.USING_TRAINED, using.text)
        assertNotEquals(TrainingTexts.USING_STANDARD, using.text)
        assertEquals(PaletteSlot.TEXT_MUTED, using.color)
    }

    @Test
    fun theVoiceOffLineIsAddedOnlyWhileVoiceControlIsOff() {
        val off = trainRow(TrainingControl.ROW_STANDARD, voiceOn = false)[1] as Box
        assertEquals(4, off.children.size)
        val voiceOffLine = off.children[3] as Label
        assertEquals(SettingsTrainIds.VOICE_OFF, voiceOffLine.id)
        assertEquals(TrainingTexts.VOICE_OFF, voiceOffLine.text)
        assertEquals(PaletteSlot.TEXT_MUTED, voiceOffLine.color)
        val on = trainRow(TrainingControl.ROW_STANDARD, voiceOn = true)[1] as Box
        assertEquals(3, on.children.size)
        assertFalse(on.children.any { it.id == SettingsTrainIds.VOICE_OFF })
    }

    @Test
    fun theRowSitsAfterTheVoiceControlRow() {
        val switches = flat(render(row = TrainingControl.ROW_STANDARD)).first { it.id == SettingsIds.SWITCHES_BLOCK } as Box
        val childIds = switches.children.map { it.id }
        val voice = childIds.indexOf(SettingsIds.SWITCH_VOICE)
        assertTrue("no Voice control row in the switches block", voice >= 0)
        assertEquals(TRAIN_TAIL, childIds.drop(voice + 1))
    }

    @Test
    fun theRowOpensTrainingWithAnOutlinedAction() {
        val open = (trainRow(TrainingControl.ROW_STANDARD, voiceOn = true)[1] as Box).children[0] as Action
        assertEquals(SettingsTrainIds.OPEN, open.id)
        assertEquals(TrainingTexts.TITLE, open.text)
        assertEquals(ScreenIntent.Setup("training-open"), open.intent)
        assertEquals(KitLook.OUTLINED, open.kit)
        assertEquals(Emphasis.SECONDARY, open.emphasis)
    }

    @Test
    fun aLockedRowShowsAnUnavailableOpenAndTheSignInLine() {
        val nodes = trainRow(TrainingControl.ROW_LOCKED, voiceOn = true)
        assertEquals(2, nodes.size)
        assertEquals(TrimStripe(SettingsIds.HAIRLINE_TRAIN), nodes[0])
        val row = nodes[1] as Box
        assertEquals(SettingsIds.TRAIN_ROW, row.id)
        assertEquals(listOf(SettingsTrainIds.OPEN, SettingsTrainIds.LOCKED), row.children.map { it.id })
        val open = row.children[0] as Action
        assertEquals(SettingsTrainIds.OPEN, open.id)
        assertEquals(TrainingTexts.TITLE, open.text)
        assertFalse("the locked open must be unavailable", open.enabled)
        assertEquals(ScreenIntent.Setup("training-open"), open.intent)
        assertEquals(KitLook.OUTLINED, open.kit)
        val signInLine = row.children[1] as Label
        assertEquals(SettingsTrainIds.LOCKED, signInLine.id)
        assertEquals(TrainingTexts.LOCKED_HINT, signInLine.text)
        assertEquals(PaletteSlot.TEXT_MUTED, signInLine.color)
    }

    @Test
    fun aLockedRowShowsTheSignInLineWhileVoiceControlIsOff() {
        val off = trainRow(TrainingControl.ROW_LOCKED, voiceOn = false)[1] as Box
        assertEquals(listOf(SettingsTrainIds.OPEN, SettingsTrainIds.LOCKED), off.children.map { it.id })
        assertFalse(off.children.any { it.id == SettingsTrainIds.HELP || it.id == SettingsTrainIds.USING || it.id == SettingsTrainIds.VOICE_OFF })
        val open = off.children[0] as Action
        assertFalse("the locked open must be unavailable while Voice control is off", open.enabled)
    }

    @Test
    fun aLockedRowInTheScreenSitsUnderTheVoiceControlSwitch() {
        val locked = render(row = TrainingControl.ROW_LOCKED)
        assertTrue(ids(locked).containsAll(listOf(SettingsIds.HAIRLINE_TRAIN, SettingsIds.TRAIN_ROW)))
        val switches = flat(locked).first { it.id == SettingsIds.SWITCHES_BLOCK } as Box
        val childIds = switches.children.map { it.id }
        val voice = childIds.indexOf(SettingsIds.SWITCH_VOICE)
        assertTrue("no Voice control row in the switches block", voice >= 0)
        assertEquals(TRAIN_TAIL, childIds.drop(voice + 1))
    }

    @Test
    fun theSignInLineIsTheApprovedWords() {
        assertEquals("Sign in and set a server address first", TrainingTexts.LOCKED_HINT)
    }
}
