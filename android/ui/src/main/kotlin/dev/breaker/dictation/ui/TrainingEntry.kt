package dev.breaker.dictation.ui

import dev.breaker.dictation.ui.render.ScreenRenderer
import dev.breaker.dictation.ui.screen.training.TrainingHostView
import dev.breaker.dictation.ui.screen.training.TrainingTexts
import dev.breaker.dictation.ui.theme.isNightMode
import dev.breaker.dictation.ui.theme.storedTheme

/**
 * Builds the speech-training screens as a view for [context].
 *
 * The view holds two pages, the recording page and the training page. The app drives it through
 * [TrainingControl]: it binds the one callback every accepted tap goes to, and shows a page for
 * plain facts. The mic that records is the app's own view, placed in the recording page's mic slot.
 *
 * The colours come from the shared reader [storedTheme], so the screens keep the stored choice; the
 * phone's own light or dark mode is resolved there.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the store the app owns, through which the stored theme is read.
 * @param micView the app's mic view, placed in the mic slot of the recording page.
 * @param doneMark the app's check view, placed in the check slot of the training page once the job is done.
 * @param usableHeightDp the window height left after the system bars, in dp, that the mic slot is sized from.
 * @param onShownMode is handed the mode the view draws in, once when the view is built, so the app can paint
 *   the mic and the check it placed here with the same mode the pages drew with.
 * @return a view that shows the training pages and also implements [TrainingControl].
 */
// The parameter types are written out in full, for the same reason as in the other entries.
fun createTrainingView(
    context: android.content.Context,
    settings: dev.breaker.dictation.core.port.SettingsStore,
    micView: android.view.View,
    doneMark: android.view.View,
    usableHeightDp: Float,
    onShownMode: (dev.breaker.shared.tokens.ThemeMode) -> Unit,
): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    return TrainingHostView(context, theme, ScreenRenderer(context), micView, doneMark, usableHeightDp, onShownMode)
}

/**
 * What the training view answers to the app: the two pages, their facts and their callback.
 *
 * The app sends plain facts only: counts, phases and flags, all as numbers or booleans. The words,
 * the layout and the rules about which control a page offers are this module's. Every call runs on
 * the main thread and draws the page again.
 */
interface TrainingControl {
    /** Holds the one callback every accepted tap goes to: the action name, one of the ACTION_ constants. */
    fun bind(onAction: (String) -> Unit)

    /** Shows the recording page for [facts] and draws it. */
    fun showRecord(facts: RecordFacts)

    /** Shows the training page for [facts] and draws it. */
    fun showTrain(facts: TrainFacts)

    /** Draws the page last shown again. */
    fun refresh()

    /** The facts of the recording page. */
    class RecordFacts(
        /** 1 for the wake phrase, 2 for the send phrase. */
        val phrase: Int,
        /** Recordings of this phrase: distinct stored and confirmed ones. */
        val stored: Int,
        /** The fewest recordings a phrase needs; supplied by the app. */
        val minimum: Int,
        /** The usual number of recordings; supplied by the app. */
        val usual: Int,
        /** The most recordings a phrase takes; supplied by the app. */
        val most: Int,
        /** Whether a take runs now. */
        val recording: Boolean,
        /** Whether the last take was judged usable and kept. */
        val kept: Boolean,
        /** One of the NOTE_ constants. */
        val note: Int,
        /** Whether any recording of any phrase exists. */
        val anyStored: Boolean,
        /** Whether this phrase has at least [minimum] recordings. */
        val canNext: Boolean,
        /** Recordings of this phrase kept on this phone and not sent: a part of [stored]. */
        val onPhone: Int = stored,
        /** The shortest take in seconds, or [NO_LIMIT_SECONDS] when the app gives no limit. */
        val minSeconds: Float = TrainingControl.NO_LIMIT_SECONDS,
        /** The longest take in seconds, or [NO_LIMIT_SECONDS] when the app gives no limit. */
        val maxSeconds: Float = TrainingControl.NO_LIMIT_SECONDS,
    )

    /** The facts of the training page. */
    class TrainFacts(
        /** Recordings of the wake phrase. */
        val wakeStored: Int,
        /** Recordings of the send phrase. */
        val sendStored: Int,
        /** The fewest recordings a phrase needs. */
        val minimum: Int,
        /** One of the STEP_ constants. */
        val step: Int,
        /** One of the FAIL_ constants. */
        val failure: Int,
        /** Whether the configured server address is plain http. */
        val plainHttp: Boolean,
        /** Whether a trained model is installed. */
        val usingTrained: Boolean,
        /** Whether anything can be deleted. */
        val anythingToDelete: Boolean,
        /** One of the CONFIRM_ constants. */
        val confirm: Int,
    )

    companion object {
        /** The action a tap on Try again sends. */
        const val ACTION_TRY_AGAIN = "training-try-again"

        /** The action a tap on Keep sends. */
        const val ACTION_KEEP = "training-keep"

        /** The action a tap on Delete last sends. */
        const val ACTION_DELETE_LAST = "training-delete-last"

        /** The action a tap on Next phrase or Done recording sends. */
        const val ACTION_NEXT = "training-next"

        /** The action a tap on Cancel sends. */
        const val ACTION_CANCEL = "training-cancel"

        /** The action a tap on Train my voice sends. */
        const val ACTION_START = "training-start"

        /** The action a tap on Use the standard phrases sends. */
        const val ACTION_STANDARD = "training-standard"

        /** The action a tap on the confirmation of Use the standard phrases sends. */
        const val ACTION_STANDARD_YES = "training-standard-yes"

        /** The action a tap on Delete everything sends. */
        const val ACTION_EVERYTHING = "training-everything"

        /** The action a tap on the confirmation of Delete everything sends. */
        const val ACTION_EVERYTHING_YES = "training-everything-yes"

        /** The action a tap on Train again sends. */
        const val ACTION_AGAIN = "training-again"

        /** The action a tap on the confirmation of Train again sends. */
        const val ACTION_AGAIN_YES = "training-again-yes"

        /** No note is shown. */
        const val NOTE_NONE = 0

        /** The take was too short. */
        const val NOTE_TOO_SHORT = 1

        /** The take was too long. */
        const val NOTE_TOO_LONG = 2

        /** The take was silent. */
        const val NOTE_SILENT = 3

        /** The take could not start. */
        const val NOTE_MIC_NOT_STARTED = 4

        /** The microphone is in use by another app. */
        const val NOTE_MIC_TAKEN = 5

        /** The microphone permission is missing. */
        const val NOTE_MIC_PERMISSION = 6

        /** The microphone was taken while a take ran. */
        const val NOTE_MIC_TAKEN_MID_TAKE = 7

        /** The take failed on the microphone. */
        const val NOTE_MIC_FAILED = 8

        /** The take could not be saved. */
        const val NOTE_NOT_SAVED = 9

        /** The last take was deleted. */
        const val NOTE_DELETED = 10

        /** The last take could not be deleted. */
        const val NOTE_DELETE_FAILED = 11

        /** The training page is idle. */
        const val STEP_IDLE = 0

        /** The app is checking an earlier training job. */
        const val STEP_CHECKING_EARLIER = 1

        /** The recordings are uploading. */
        const val STEP_UPLOADING = 2

        /** The training job is queued on the server. */
        const val STEP_QUEUED = 3

        /** The training job is running on the server. */
        const val STEP_RUNNING = 4

        /** The training job is done and the model is ready to fetch. */
        const val STEP_DONE = 5

        /** The trained model is being installed. */
        const val STEP_INSTALLING = 6

        /** The trained model is installed. */
        const val STEP_INSTALLED = 7

        /** The recordings and the trained model are being deleted. */
        const val STEP_DELETING = 8

        /** The trained model is being taken out, so that the standard phrases are used; the recordings stay. */
        const val STEP_TO_STANDARD = 9

        /** No failure is shown. */
        const val FAIL_NONE = 0

        /** The person is not signed in. */
        const val FAIL_NOT_SIGNED_IN = 1

        /** No server is set. */
        const val FAIL_NO_SERVER = 2

        /** The server could not be reached; try again later. */
        const val FAIL_TRY_LATER = 3

        /** The training failed on the server. */
        const val FAIL_TRAINING_FAILED = 4

        /** There are too few recordings to train. */
        const val FAIL_NEEDS_MORE = 5

        /** The server refused the trained model. */
        const val FAIL_MODEL_REFUSED = 6

        /** The phone could not keep the recordings. */
        const val FAIL_THIS_PHONE = 7

        /** A delete on the server is still pending. */
        const val FAIL_DELETE_PENDING = 8

        /** The trained model could not be turned on. */
        const val FAIL_NOT_TURNED_ON = 9

        /** The server did not accept the recordings, so nothing was trained. */
        const val FAIL_UPLOAD_REFUSED = 10

        /** No confirmation is shown. */
        const val CONFIRM_NONE = 0

        /** The confirmation for using the standard phrases is shown. */
        const val CONFIRM_STANDARD = 1

        /** The confirmation for deleting everything is shown. */
        const val CONFIRM_EVERYTHING = 2

        /** The confirmation for training again is shown. */
        const val CONFIRM_AGAIN = 3

        /** The Settings training row is not shown. */
        const val ROW_HIDDEN = 0

        /** The Settings training row shows the standard phrases. */
        const val ROW_STANDARD = 1

        /** The Settings training row shows the trained phrases. */
        const val ROW_TRAINED = 2

        /** The Settings training row shows its open button unavailable with a line that says what to do first. */
        const val ROW_LOCKED = 3

        /** The take limit when the app gives none: the recording page then shows no limit line. */
        const val NO_LIMIT_SECONDS: Float = 0f

        /** What a screen reader reads for the idle mic on the recording page. */
        val MIC_LABEL: String get() = TrainingTexts.MIC_LABEL

        /** What a screen reader reads for the recording mic while it records. */
        val MIC_STOP_LABEL: String get() = TrainingTexts.MIC_STOP_LABEL
    }
}
