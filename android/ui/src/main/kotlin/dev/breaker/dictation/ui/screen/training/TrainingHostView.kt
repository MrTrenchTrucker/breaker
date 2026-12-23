package dev.breaker.dictation.ui.screen.training

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.render.ScreenRenderer
import dev.breaker.dictation.ui.render.controls.DownloadBarView
import dev.breaker.dictation.ui.render.openForBleed
import dev.breaker.dictation.ui.render.placeInSlot
import dev.breaker.dictation.ui.render.placeMicSlot
import dev.breaker.dictation.ui.render.revealOnceLaidOut
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/**
 * The view the app puts on the display for the two training pages.
 *
 * A scroll view that answers [TrainingControl]: it holds the last facts the app handed in for the
 * page shown and the callback [bind] stored, and every drawing renders the page from the held
 * state. A redraw removes the child drawn before and adds the new one. The record page places the
 * app's mic view in its mic slot. The training page places the model download bar, drawn in its
 * working state, while the job is queued or running, and the app's check view once the job is done.
 * The bar is one view kept for the life of the host, so a redraw does not restart its movement.
 * A question that opens is scrolled into view, because it can stand below the visible part of the page.
 * A tap on a control reaches the bound callback only when the page offers that control in its current
 * state. Before [bind] there is no callback, so a tap does nothing.
 *
 * Everything here runs on the main thread: taps and drawings. There is no thread, no posted work
 * and no lock.
 */
internal class TrainingHostView(
    context: Context,
    private val theme: Theme,
    private val renderer: ScreenRenderer,
    private val micView: View,
    private val doneMark: View,
    private val usableHeightDp: Float,
    private val onShownMode: (dev.breaker.shared.tokens.ThemeMode) -> Unit,
) : ScrollView(context), TrainingControl {

    /** The page drawn last; [NONE] until the app shows one. */
    private enum class Page { NONE, RECORD, TRAIN }

    private var page: Page = Page.NONE

    /** The state of the record page, set by [showRecord]. */
    private var record: RecordState? = null

    /** The state of the training page, set by [showTrain]. */
    private var train: TrainState? = null

    /** The callback a control tap calls, set by [bind] and absent before it. */
    private var onAction: (String) -> Unit = {}

    /** The model download bar the training page shows while the job runs; drawn in its working state. */
    private val progressBar: DownloadBarView = DownloadBarView(context, theme)

    init {
        openForBleed()
        onShownMode(theme.mode)
    }

    /** Stores the callback every accepted tap goes to. A tap before this call does nothing. */
    override fun bind(onAction: (String) -> Unit) {
        this.onAction = onAction
    }

    /** Shows the recording page for [facts] and draws it. */
    override fun showRecord(facts: TrainingControl.RecordFacts) {
        record = facts.toState()
        page = Page.RECORD
        draw()
    }

    /** Shows the training page for [facts] and draws it. */
    override fun showTrain(facts: TrainingControl.TrainFacts) {
        val before: TrainState? = train
        val shown: TrainState = facts.toState()
        train = shown
        page = Page.TRAIN
        draw()
        if (opensQuestion(before, shown)) revealOnceLaidOut(this, TrainingIds.TRAIN_CONFIRM_BLOCK)
    }

    /** Draws the page shown last again, from the state held for it. */
    override fun refresh() {
        draw()
    }

    /** Removes the child drawn before, then renders the page held last and adds the new child. */
    private fun draw() {
        val screen: Screen = when (page) {
            Page.NONE -> return
            Page.RECORD -> TrainingRecordScreen().render(record ?: return)
            Page.TRAIN -> TrainingTrainScreen().render(train ?: return)
        }
        removeAllViews()
        val rendered = renderer.render(screen, theme, ::onIntent)
        if (page == Page.RECORD) {
            placeMicSlot(rendered, micView, TrainingIds.RECORD_MIC, usableHeightDp, resources.displayMetrics.density)
        }
        if (page == Page.TRAIN) placeTrainSlots(rendered)
        addView(rendered, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
    }

    /** Places the progress bar while the job is queued or running, and the app's check once the job is done. */
    private fun placeTrainSlots(rendered: View) {
        val state: TrainState = train ?: return
        if (state.progressOffered) {
            progressBar.setWorking()
            placeInSlot(rendered, progressBar, TrainingIds.TRAIN_PROGRESS)
        }
        if (state.markOffered) placeInSlot(rendered, doneMark, TrainingIds.TRAIN_MARK)
    }

    /**
     * Back goes to the activity, which closes the screen the way its own Back does. A setup
     * intent is passed to the bound callback only when the page drawn last offers that action in
     * its current state. Every other intent is ignored.
     */
    private fun onIntent(intent: ScreenIntent) {
        if (intent == ScreenIntent.Back) {
            (context as? Activity)?.onBackPressed()
            return
        }
        if (intent !is ScreenIntent.Setup) return
        if (accepts(intent.action)) onAction(intent.action)
    }

    /** Whether the page drawn last offers [action] in the state it is in now. */
    private fun accepts(action: String): Boolean = when (page) {
        Page.NONE -> false
        Page.RECORD -> record?.let { TrainingIntentRules.acceptsRecord(action, it) } ?: false
        Page.TRAIN -> train?.let { TrainingIntentRules.acceptsTrain(action, it) } ?: false
    }
}
