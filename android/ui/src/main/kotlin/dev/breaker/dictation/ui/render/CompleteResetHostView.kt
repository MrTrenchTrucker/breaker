package dev.breaker.dictation.ui.render

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.breaker.dictation.ui.CompleteResetControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.completereset.CompleteResetIntentHandler
import dev.breaker.dictation.ui.screen.completereset.CompleteResetNodeIds
import dev.breaker.dictation.ui.screen.completereset.CompleteResetState
import dev.breaker.dictation.ui.screen.completereset.CompleteResetTexts
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/*
 * The view the app puts on the display for the complete a reset screen.
 *
 * It holds a user name box and three boxes for the reset code, the new password and the new password
 * again, built once and kept in a column between holders. A redraw replaces only what the kit draws in
 * the holders (the title, the captions, the submit control and the state line) and never touches the
 * boxes. The submit control takes the user name as a String, takes the three password boxes as new
 * arrays, hands them to the handler, and then always wipes the three password boxes, whether the reset
 * was refused or not. The user name box keeps its text. The view never keeps a typed array in a field.
 *
 * Everything here runs on the main side of the display: taps, attachment and the answers from the app.
 */

internal class CompleteResetHostView(
    context: Context,
    private val theme: Theme,
    private val handler: CompleteResetIntentHandler,
) : ScrollView(context), CompleteResetControl {

    /** The state last drawn, carried into the next drawing so taps read what is on screen. */
    private var drawn: CompleteResetState = handler.current()

    private val density: Float = context.resources.displayMetrics.density
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val titleHolder = FrameLayout(context)
    private val userCaption = FrameLayout(context)
    private val userField = UsernameEntryView(context, theme, CompleteResetTexts.USERNAME_LABEL)
    private val codeCaption = FrameLayout(context)
    private val codeField = PasswordEntryView(context, theme, CompleteResetTexts.CODE_LABEL)
    private val newCaption = FrameLayout(context)
    private val newField = PasswordEntryView(context, theme, CompleteResetTexts.NEW_LABEL)
    private val againCaption = FrameLayout(context)
    private val againField = PasswordEntryView(context, theme, CompleteResetTexts.AGAIN_LABEL)
    private val bottomHolder = FrameLayout(context)

    init {
        column.addView(titleHolder)
        column.addView(userCaption)
        column.addView(userField, inputParams())
        column.addView(codeCaption)
        column.addView(codeField, inputParams())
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

    /** Redraws the kit segments from [state], keeping the scroll position and the four text boxes. */
    private fun show(state: CompleteResetState) {
        val held = scrollY
        place(titleHolder, titleSegment())
        place(userCaption, captionSegment("completereset.user", CompleteResetTexts.USERNAME_LABEL))
        place(codeCaption, captionSegment("completereset.code", CompleteResetTexts.CODE_LABEL))
        place(newCaption, captionSegment("completereset.new", CompleteResetTexts.NEW_LABEL))
        place(againCaption, captionSegment("completereset.again", CompleteResetTexts.AGAIN_LABEL))
        place(bottomHolder, bottomSegment(state.line()))
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
        scrollTo(0, held)
    }

    /** Replaces what [holder] shows with the freshly rendered [segment]. */
    private fun place(holder: FrameLayout, segment: Box) {
        holder.removeAllViews()
        holder.addView(
            renderer.render(Screen("completereset", CompleteResetTexts.TITLE, listOf(segment)), theme, ::onIntent),
            FrameLayout.LayoutParams(MATCH, WRAP),
        )
    }

    /** Runs the submit when the submit control is tapped; any other tap only redraws. */
    private fun onIntent(intent: ScreenIntent) {
        if (intent is ScreenIntent.Setup && intent.action == CompleteResetNodeIds.SUBMIT) {
            submitNow()
        } else {
            show(handler.current())
        }
    }

    /**
     * Takes the user name and the three password boxes, hands them to the handler, which zero-fills the
     * arrays, and wipes the three password boxes in the finally, also when the handler throws. The user
     * name box is not wiped. The view then redraws from the state the handler holds.
     */
    private fun submitNow() {
        val username = userField.typedName()
        val code = codeField.takeTyped()
        val replacement = newField.takeTyped()
        val again = againField.takeTyped()
        try {
            drawn = handler.submit(username, code, replacement, again)
        } finally {
            wipeBoxes()
        }
        show(drawn)
    }

    /** Overwrites and empties the three password boxes. */
    private fun wipeBoxes() {
        codeField.wipeTyped()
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

    /** The reset is done: the three password boxes are wiped, and the user name box keeps its text. */
    override fun done() {
        wipeBoxes()
        drawn = handler.done()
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
    id = "completereset.top",
    background = PaletteSlot.BACKGROUND,
    children = listOf(Label("completereset.title", CompleteResetTexts.TITLE, TypeRole.BODY, PaletteSlot.TEXT)),
)

/** A kit node above a box: the caption of that box. */
private fun captionSegment(id: String, text: String): Box = Box(
    id = id,
    background = PaletteSlot.BACKGROUND,
    children = listOf(Label("$id.caption", text, TypeRole.BODY, PaletteSlot.TEXT_MUTED)),
)

/** The kit node below the last box: the submit control and, when the state shows one, the state line. */
private fun bottomSegment(line: String?): Box = Box(
    id = "completereset.bottom",
    background = PaletteSlot.BACKGROUND,
    children = buildList {
        val submit = ScreenIntent.Setup(CompleteResetNodeIds.SUBMIT)
        add(Action(CompleteResetNodeIds.SUBMIT, CompleteResetTexts.SUBMIT, intent = submit))
        if (line != null) {
            add(Label("completereset.line", line, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
        }
    },
)
