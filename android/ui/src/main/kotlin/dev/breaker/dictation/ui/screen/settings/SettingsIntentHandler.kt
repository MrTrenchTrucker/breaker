package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.theme.Theme
import dev.breaker.dictation.ui.theme.ThemeController
import dev.breaker.dictation.ui.theme.ThemeOutcome
import dev.breaker.dictation.ui.theme.Themes
import dev.breaker.dictation.ui.write.WriteResult
import dev.breaker.dictation.ui.write.writeThrough

/*
 * The settings screen's memory, and the one place an intent is acted on.
 *
 * The screen itself is pure: it describes a tree and turns an intent into an
 * edit, and knows nothing of what happened. This class is what connects the two
 * halves, so it is also the only place that can know whether the settings were
 * read, whether the last action took effect, and therefore which message, if
 * any, belongs above the rows.
 *
 * Every action ends by building the whole result again rather than by patching
 * the tree that is already on the display. A tree has no field for "this label is
 * now stale", so a screen that was correct a moment ago can only be brought
 * forward by being replaced, and replacing it means asking the pure screen again
 * with the settings and theme as they are now.
 */

/** A screen tree and the scheme to draw it in, ready to hand to the renderer. */
internal data class Rendered(
    val screen: Screen,
    val theme: Theme,
)

/**
 * Acts on the intents the settings screen reports and says what to draw next.
 *
 * Two pieces of state are held: [known], the settings as last read or saved, and
 * [notice], the message for the action that did not take effect. Neither is
 * written to any storage of its own; both are derived from the store the caller
 * passes in.
 *
 * [known] can be stale for the fields a theme action does not touch. A theme
 * change goes through the theme controller, which reads and writes the store
 * itself, so the copy held here still carries whatever the non-theme fields held
 * when this class was built. The rows are refreshed on the next settings write,
 * and the theme rows are never stale because they come from the controller.
 *
 * The constructor never throws. When the settings cannot be read, [known] is
 * null, which the screen draws as a tree with no value rows at all rather than
 * one filled with defaults the user never chose, and the notice says the
 * settings could not be read.
 *
 * A message is never assembled from a value or from an exception's own text: a
 * failed write leaves the stored settings as they were, so any value in the
 * message would describe something not in force. The texts are fixed in [Notice].
 *
 * Call it from the main thread only; it does no locking.
 *
 * @param settings the store the app owns, through which every change is written.
 * @param themes the theme choice, read and written through the same store.
 * @param screen the pure screen, which draws and offers edits.
 */
internal class SettingsIntentHandler(
    private val settings: SettingsStore,
    private val themes: ThemeController,
    private val screen: SettingsScreen,
) {
    private var known: AppSettings? = readSettings()

    private var notice: Notice? = if (known == null || !themes.state.loaded) Notice.COULD_NOT_READ else null

    /** The speech model row to draw with the next screen; the host sets it before it asks for a screen. */
    private var model: ModelRow = ModelRow.READY

    /** Whether the signed-out block should show; set by the host on each drawing. */
    private var signedOut: Boolean = false

    /** Whether the change-password row is drawn; set by the host on each drawing, off until then. */
    private var changePasswordShown: Boolean = false

    /** Whether the devices row is drawn; set by the host on each drawing, off until then. */
    private var devicesShown = false

    /**
     * The app's reading of the stored server addresses, or null when no provider was wired.
     *
     * The host reads its provider once per drawing and sets the value here, so every part of one
     * screen draws the same state rather than each asking again.
     */
    private var serverAddressStatus: ServerAddressStatus? = null

    /** The row that opens the training pages, one of the ROW constants of TrainingControl; hidden until the host sets it. */
    private var trainingRow: Int = TrainingControl.ROW_HIDDEN

    /** Answers the voice phrases' row; null draws none, and nothing is drawn until the host sets it. */
    private var phrases: () -> PhraseRow? = { null }

    /** The app's sentence for a refused download of the voice phrases, or null when there is none. */
    private var phraseRefusal: String? = null

    /**
     * Whether the screen built last shows the voice phrases as downloading. It comes from the one answer that screen
     * is built from, so the bar the host places and the words of the row never disagree.
     */
    var phrasesDownloading: Boolean = false
        private set

    /** Sets the speech model row that the screens drawn from now on show. */
    fun showing(row: ModelRow) {
        model = row
    }

    /** Sets whether the signed-out block is drawn. */
    fun showingSignedOut(signedOut: Boolean) {
        this.signedOut = signedOut
    }

    /** Sets whether the change-password row is drawn. */
    fun showingChangePassword(shown: Boolean) {
        changePasswordShown = shown
    }

    /** Sets whether the devices row is drawn. */
    fun showingDevices(shown: Boolean) {
        devicesShown = shown
    }

    /**
     * Sets the app's reading of the stored server addresses for the screens drawn from now on.
     *
     * The host calls its provider once per drawing and hands over that value, so the status line
     * and anything else on one screen describe the same moment.
     */
    fun showingServerAddressStatus(status: ServerAddressStatus?) {
        serverAddressStatus = status
    }

    /** Sets the row that opens the training pages for the screens drawn from now on. */
    fun showingTrainingRow(row: Int) {
        trainingRow = row
    }

    /**
     * Sets the reading of the voice phrases for the screens drawn from now on. It is asked once at each drawing,
     * once the intent is acted on, so the press that turns Voice control on is answered with the row as it is then.
     */
    fun showingPhrases(row: () -> PhraseRow?) {
        phrases = row
    }

    /** Sets the sentence of a refused download for the screens drawn from now on; null takes it away. */
    fun showingPhraseRefusal(sentence: String?) {
        phraseRefusal = sentence
    }

    /** The screen as it stands now, without acting on anything. */
    fun current(): Rendered = render()

    /**
     * Acts on [intent] and returns the screen as it stands afterwards.
     *
     * The `when` names every intent the sealed hierarchy has, so an intent added
     * later is a compile error here rather than a tap that does nothing.
     */
    fun handle(intent: ScreenIntent): Rendered {
        when (intent) {
            ScreenIntent.ToggleTheme -> notice = themeNotice(themes.toggle())
            ScreenIntent.UseSystemTheme -> notice = themeNotice(themes.useSystem())
            is ScreenIntent.SetThemeMode -> notice = setThemeNotice(intent.mode)
            is ScreenIntent.SetRoutingMode -> writeSetting(intent)
            is ScreenIntent.SetSetting -> writeSetting(intent)
            // The rows are the stored list, so the row actions save through the same path.
            is ScreenIntent.AddServerAddress -> writeSetting(intent)
            is ScreenIntent.RemoveServerAddress -> writeSetting(intent)
            is ScreenIntent.MoveServerAddressUp -> writeSetting(intent)
            is ScreenIntent.MoveServerAddressDown -> writeSetting(intent)
            // The setup walk-through has its own screen and handler; this screen offers no such control.
            is ScreenIntent.Setup -> notice = Notice.NOT_ACCEPTED
            is ScreenIntent.History -> notice = Notice.NOT_ACCEPTED
            is ScreenIntent.Home -> notice = Notice.NOT_ACCEPTED
            is ScreenIntent.About -> notice = Notice.NOT_ACCEPTED
            // The settings screen has no back control: a Back changes neither the settings nor the message.
            ScreenIntent.Back -> Unit
        }
        return render()
    }

    /**
     * Turns a theme outcome into a message or its absence.
     *
     * A stored choice that was already in force is not a failure, so it leaves
     * no message behind; the next successful change clears an earlier one.
     */
    private fun themeNotice(outcome: ThemeOutcome): Notice? = when (outcome) {
        ThemeOutcome.CHANGED, ThemeOutcome.UNCHANGED -> null
        ThemeOutcome.COULD_NOT_READ -> Notice.COULD_NOT_READ
        ThemeOutcome.COULD_NOT_SAVE -> Notice.COULD_NOT_SAVE
    }

    /**
     * Stores the scheme named [name], which must be exactly the name of one stored mode.
     *
     * A name that is not one of them is refused before the store is touched, as a
     * setting the screen does not offer is.
     */
    private fun setThemeNotice(name: String): Notice? {
        val mode = StoredThemeMode.entries.firstOrNull { it.name == name } ?: return Notice.NOT_ACCEPTED
        return themeNotice(themes.set(mode))
    }

    /**
     * Applies a settings change the screen is willing to make.
     *
     * An intent the screen does not offer is refused here, before the store is
     * touched at all, so nothing is read and nothing is written for a request
     * that could not have been carried out.
     */
    private fun writeSetting(intent: ScreenIntent) {
        val edit = screen.editFor(intent)
        if (edit == null) {
            notice = refusalNotice(intent)
            return
        }
        when (val result = writeThrough(settings, edit)) {
            // An edit that changed nothing is still a read that succeeded, so the
            // rows follow it and the message of an earlier failure goes away.
            is WriteResult.Saved -> {
                known = result.settings
                notice = null
            }
            is WriteResult.Unchanged -> {
                known = result.settings
                notice = null
            }
            WriteResult.FailedToLoad -> notice = Notice.COULD_NOT_READ
            WriteResult.FailedToSave -> notice = Notice.COULD_NOT_SAVE
            // An edit that refused is answered the same way as one the screen refused
            // before the store: an address row keeps the address message.
            WriteResult.Refused -> notice = refusalNotice(intent)
        }
    }

    /**
     * The message for a change the screen refused: the address message for a server
     * address row, and the general message for anything else.
     */
    private fun refusalNotice(intent: ScreenIntent): Notice =
        if ((intent is ScreenIntent.SetSetting && intent.key in SERVER_ROW_KEYS) ||
            (intent is ScreenIntent.AddServerAddress && !intent.typed.isNullOrBlank()))
            Notice.ADDRESS_NOT_USABLE
        else
            Notice.NOT_ACCEPTED

    /** The settings as they are stored, or null when they could not be read. */
    private fun readSettings(): AppSettings? = try {
        settings.load()
    } catch (loadFailure: Exception) {
        null
    }

    /**
     * Builds the whole result from the state as it is now.
     *
     * This runs after the write, never before, which is what makes the rows and
     * the scheme describe the change rather than the moment before it.
     */
    private fun render(): Rendered {
        val reading = phrases()
        phrasesDownloading = reading is PhraseRow.Downloading
        return Rendered(
            screen = screen.render(known, themes.state, notice, model, signedOut = signedOut, serverAddressStatus = serverAddressStatus, trainingRow = trainingRow, changePasswordShown = changePasswordShown, devicesShown = devicesShown, phrases = refusedPhraseRow(reading, phraseRefusal)),
            theme = Themes.of(themes.state.shown),
        )
    }
}
