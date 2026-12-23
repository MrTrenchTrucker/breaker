package dev.breaker.dictation.ui.render

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.breaker.dictation.ui.ChangePasswordControl
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordIntentHandler
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordNodeIds
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordState
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordTexts
import dev.breaker.dictation.ui.screen.changepassword.changePasswordBottom
import dev.breaker.dictation.ui.screen.changepassword.changePasswordHead
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/*
 * The view the app puts on the display for the change password screen.
 *
 * It holds three password boxes, for the current password, the new password and the new password
 * again, built once and kept in a column between holders. A redraw replaces only what the kit draws
 * in the holders (the title bar, the captions, the submit control and the state line) and never touches
 * the three boxes. The submit control takes each box as a new array, hands the three arrays to the
 * handler, and then always wipes the three boxes, whether the change was refused or not. The view
 * never keeps a typed array in a field.
 *
 * While the question about lost agent results stands, its two controls take the place of the submit
 * control. A view that leaves the window leaves the question.
 *
 * The back arrow asks the activity for its own back press, in every state.
 *
 * Everything here runs on the main thread: taps, attachment and the answers from the app.
 */

internal class ChangePasswordHostView(
    context: Context,
    private val theme: Theme,
    private val handler: ChangePasswordIntentHandler,
) : ScrollView(context), ChangePasswordControl {

    /** The state last drawn, carried into the next drawing so taps read what is on screen. */
    private var drawn: ChangePasswordState = handler.current()

    private val density: Float = context.resources.displayMetrics.density
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val titleHolder = FrameLayout(context)
    private val currentCaption = FrameLayout(context)
    private val currentField = PasswordEntryView(context, theme, ChangePasswordTexts.CURRENT_LABEL)
    private val newCaption = FrameLayout(context)
    private val newField = PasswordEntryView(context, theme, ChangePasswordTexts.NEW_LABEL)
    private val againCaption = FrameLayout(context)
    private val againField = PasswordEntryView(context, theme, ChangePasswordTexts.AGAIN_LABEL)
    private val bottomHolder = FrameLayout(context)

    init {
        column.addView(titleHolder)
        column.addView(currentCaption)
        column.addView(currentField, inputParams())
        column.addView(newCaption)
        column.addView(newField, inputParams())
        column.addView(againCaption)
        column.addView(againField, inputParams())
        column.addView(bottomHolder)
        addView(column)
        openForBleed()
        show(drawn)
    }

    /** Full width, as tall as the box, with the small spacing token below it. */
    private fun inputParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH, WRAP).apply {
            bottomMargin = (spaceDp(theme.metrics, Space.S) * density).toInt()
        }

    /** Redraws the kit segments from [state], keeping the scroll position and the three text boxes. */
    private fun show(state: ChangePasswordState) {
        val held = scrollY
        place(titleHolder, changePasswordHead())
        place(currentCaption, captionSegment("changepassword.current", ChangePasswordTexts.CURRENT_LABEL))
        place(newCaption, captionSegment("changepassword.new", ChangePasswordTexts.NEW_LABEL))
        place(againCaption, captionSegment("changepassword.again", ChangePasswordTexts.AGAIN_LABEL))
        place(bottomHolder, changePasswordBottom(state))
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
        scrollTo(0, held)
    }

    /** Replaces what [holder] shows with the freshly rendered [segment]. */
    private fun place(holder: FrameLayout, segment: Box) {
        place(holder, listOf(segment))
    }

    /** Replaces what [holder] shows with the freshly rendered [nodes], in order. */
    private fun place(holder: FrameLayout, nodes: List<Node>) {
        holder.removeAllViews()
        holder.addView(
            renderer.render(Screen(ChangePasswordNodeIds.SCREEN, ChangePasswordTexts.TITLE, nodes), theme, ::onIntent),
            FrameLayout.LayoutParams(MATCH, WRAP),
        )
    }

    /**
     * Back goes to the activity, which leaves the screen the way its own Back does. The submit and the
     * answers to the question run their control; any other tap only redraws.
     */
    private fun onIntent(intent: ScreenIntent) {
        if (intent == ScreenIntent.Back) {
            (context as? Activity)?.onBackPressed()
            return
        }
        when ((intent as? ScreenIntent.Setup)?.action) {
            ChangePasswordNodeIds.SUBMIT -> submitNow()
            ChangePasswordNodeIds.ANYWAY -> {
                drawn = handler.anyway()
                show(drawn)
            }
            ChangePasswordNodeIds.LEAVE -> {
                wipeBoxes()
                drawn = handler.leaveIt()
                show(drawn)
            }
            else -> show(handler.current())
        }
    }

    /**
     * Takes the three typed passwords as new arrays and hands them to the handler, which zero-fills
     * them. The three boxes are wiped in the finally, also when the handler throws, and then the view
     * redraws from the state the handler holds. No array is kept here.
     */
    private fun submitNow() {
        val current = currentField.takeTyped()
        val replacement = newField.takeTyped()
        val again = againField.takeTyped()
        try {
            drawn = handler.submit(current, replacement, again)
        } finally {
            wipeBoxes()
        }
        show(drawn)
    }

    /** Overwrites and empties the three boxes. */
    private fun wipeBoxes() {
        currentField.wipeTyped()
        newField.wipeTyped()
        againField.wipeTyped()
    }

    override fun refresh() {
        drawn = handler.refresh()
        show(drawn)
    }

    override fun busy() {
        drawn = handler.busy()
        show(drawn)
    }

    override fun held() {
        drawn = handler.held()
        show(drawn)
    }

    /** The change is done: the three boxes are wiped too, so no typed password stays on the screen. */
    override fun done() {
        wipeBoxes()
        drawn = handler.done()
        show(drawn)
    }

    /** The change is done with agent results lost: the boxes are wiped as for [done]. */
    override fun done(lostResults: Int) {
        wipeBoxes()
        drawn = handler.done(lostResults)
        show(drawn)
    }

    /** Asks about agent results that would be lost; a view that is off the window leaves it at once. */
    override fun askLostResults(lostResults: Int, anyway: () -> Unit, leave: () -> Unit) {
        if (!isAttachedToWindow) {
            leave()
            return
        }
        drawn = handler.ask(lostResults, anyway, leave)
        show(drawn)
    }

    override fun wrongCurrent() {
        drawn = handler.wrongCurrent()
        show(drawn)
    }

    override fun signInAgain() {
        drawn = handler.signInAgain()
        show(drawn)
    }

    override fun failed(line: String?) {
        drawn = handler.failed(line)
        show(drawn)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        drawn = handler.current()
        show(drawn)
    }

    override fun onDetachedFromWindow() {
        drawn = handler.leaveIt()
        super.onDetachedFromWindow()
    }

    private val renderer get() = ScreenRenderer(context)
}

/** The layout size that fills the width. */
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** The layout size that wraps the content. */
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** A kit node above a box: the caption of that box. */
private fun captionSegment(id: String, text: String): Box = Box(
    id = id,
    background = PaletteSlot.BACKGROUND,
    children = listOf(Label("$id.caption", text, TypeRole.BODY, PaletteSlot.TEXT_MUTED)),
)
