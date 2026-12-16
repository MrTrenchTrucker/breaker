package dev.breaker.dictation.ui.render

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.breaker.dictation.ui.ChangePasswordControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordIntentHandler
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordNodeIds
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordState
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordTexts
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/*
 * The view the app puts on the display for the change password screen.
 *
 * It holds three password boxes, for the current password, the new password and the new password
 * again, built once and kept in a column between holders. A redraw replaces only what the kit draws
 * in the holders (the title, the captions, the submit control and the state line) and never touches
 * the three boxes. The submit control takes each box as a new array, hands the three arrays to the
 * handler, and then always wipes the three boxes, whether the change was refused or not. The view
 * never keeps a typed array in a field.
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
        place(titleHolder, titleSegment())
        place(currentCaption, captionSegment("changepassword.current", ChangePasswordTexts.CURRENT_LABEL))
        place(newCaption, captionSegment("changepassword.new", ChangePasswordTexts.NEW_LABEL))
        place(againCaption, captionSegment("changepassword.again", ChangePasswordTexts.AGAIN_LABEL))
        place(bottomHolder, bottomSegment(state.line()))
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
        scrollTo(0, held)
    }

    /** Replaces what [holder] shows with the freshly rendered [segment]. */
    private fun place(holder: FrameLayout, segment: Box) {
        holder.removeAllViews()
        holder.addView(
            renderer.render(Screen("changepassword", ChangePasswordTexts.TITLE, listOf(segment)), theme, ::onIntent),
            FrameLayout.LayoutParams(MATCH, WRAP),
        )
    }

    /** Runs the submit when the submit control is tapped; any other tap only redraws. */
    private fun onIntent(intent: ScreenIntent) {
        if (intent is ScreenIntent.Setup && intent.action == ChangePasswordNodeIds.SUBMIT) {
            submitNow()
        } else {
            show(handler.current())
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

    private val renderer get() = ScreenRenderer(context)
}

/** The layout size that fills the width. */
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** The layout size that wraps the content. */
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** The kit node above the first box: the screen title. */
private fun titleSegment(): Box = Box(
    id = "changepassword.top",
    background = PaletteSlot.BACKGROUND,
    children = listOf(Label("changepassword.title", ChangePasswordTexts.TITLE, TypeRole.BODY, PaletteSlot.TEXT)),
)

/** A kit node above a box: the caption of that box. */
private fun captionSegment(id: String, text: String): Box = Box(
    id = id,
    background = PaletteSlot.BACKGROUND,
    children = listOf(Label("$id.caption", text, TypeRole.BODY, PaletteSlot.TEXT_MUTED)),
)

/** The kit node below the last box: the submit control and, when the state shows one, the state line. */
private fun bottomSegment(line: String?): Box = Box(
    id = "changepassword.bottom",
    background = PaletteSlot.BACKGROUND,
    children = buildList {
        val submit = ScreenIntent.Setup(ChangePasswordNodeIds.SUBMIT)
        add(Action(ChangePasswordNodeIds.SUBMIT, ChangePasswordTexts.SUBMIT, intent = submit))
        if (line != null) {
            add(Label("changepassword.line", line, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
        }
    },
)
