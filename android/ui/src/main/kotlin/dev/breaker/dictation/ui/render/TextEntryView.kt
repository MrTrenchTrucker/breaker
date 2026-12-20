package dev.breaker.dictation.ui.render

import android.content.Context
import dev.breaker.dictation.ui.screen.settings.ServerAddressEntry
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import dev.breaker.dictation.ui.controls.ControlPart
import dev.breaker.dictation.ui.controls.ControlsFactors
import dev.breaker.dictation.ui.controls.ControlsGeometry
import dev.breaker.dictation.ui.controls.ControlsPalette
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.ValueField
import dev.breaker.dictation.ui.screen.settings.SERVER_ROW_ADD_ID
import dev.breaker.dictation.ui.screen.settings.SERVER_ROW_KEYS
import dev.breaker.dictation.ui.screen.settings.ServerDraft
import dev.breaker.dictation.ui.screen.settings.controlStoredCount
import dev.breaker.dictation.ui.screen.settings.serverRowActions
import dev.breaker.dictation.ui.screen.settings.serverRowKey
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/**
 * The value box as a real text input: one line of text that reports the typed text as a setting
 * under the node's key. The save moments are the Done key and the loss of focus; a loss of focus
 * is checked after the next layout, so a box that a redraw removed commits nothing.
 *
 * The fill and the outline are painted with the same kit calls as the kit's text field. That is a
 * deliberate copy, because the kit's field takes no typing and keeps its paint private. The view
 * holds no state of its own beyond the commit rule, and it never logs or prints the text.
 */
internal class TextEntryView(
    context: Context,
    private val theme: Theme,
    node: ValueField,
    internal val entryKey: String,
    onIntent: (ScreenIntent) -> Unit,
) : EditText(context) {

    private val density: Float = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val startText: String = if (node.muted) "" else node.text
    private val rule = EntryCommitRule(startText) { typed ->
        onIntent(ScreenIntent.SetSetting(entryKey, typed))
    }

    init {
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_DONE
        background = null
        val side = (spaceDp(theme.metrics, Space.S) * density).toInt()
        setPadding(side, side, side, side)
        minHeight = touchTargetPx(theme.metrics.minTouchTargetDp.toFloat(), density)
        setTextColor(theme.color(PaletteSlot.TEXT).argb)
        setHintTextColor(theme.color(PaletteSlot.TEXT_MUTED).argb)
        hint = if (node.muted) node.text else null
        setText(startText)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshAddButton()
                refreshRowControls()
            }
        })
        setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                rule.finished(text.toString())
                true
            } else {
                false
            }
        }
    }

    /** A draft row (blank when drawn) shows Add while it holds typed text, and hides Add again when it is cleared. A stored row leaves Add alone. */
    private fun refreshAddButton() {
        if (startText.isNotBlank()) return
        val typed = text.toString().isNotBlank()
        rootView.findViewWithTag<View>(SERVER_ROW_ADD_ID)?.visibility = if (typed) View.VISIBLE else View.GONE
    }

    /**
     * Draws every server row control for the rows on screen and the focused typed row, the way a press reads them. The count
     * is the stored rows, plus the focused row when a press would save its text. A control that can act is shown and enabled,
     * and a control that cannot act is hidden. It runs on each text change and each focus change, so a Remove or a Move is
     * shown exactly when the press would go through. A control that the last screen build did not draw is not added here:
     * the next screen build draws it.
     */
    private fun refreshRowControls() {
        if (!isAttachedToWindow) return
        val root = rootView
        val entries = textEntries(root).filter { it.entryKey in SERVER_ROW_KEYS }
        val rowCount = entries.size
        val stored = entries.count { it.storedText().isNotEmpty() }
        val focused = root.findFocus() as? TextEntryView
        val focusedRow = focused?.let { SERVER_ROW_KEYS.indexOf(it.entryKey) } ?: -1
        val draft = if (focused != null && focusedRow >= 0) ServerDraft(focusedRow, focused.text.toString()) else null
        val count = controlStoredCount(stored, draft)
        for (index in 0 until rowCount) {
            serverRowActions(index, rowCount, count).forEach { action ->
                root.findViewWithTag<View>(action.id)?.let { view ->
                    view.isEnabled = action.enabled
                    view.visibility = if (action.enabled) View.VISIBLE else View.GONE
                }
            }
        }
    }

    /** The text the entry started with: the stored text, or nothing for a blank row. */
    internal fun storedText(): String = startText

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) post { if (isAttachedToWindow) rule.finished(text.toString()) }
        post { refreshRowControls() }
        // The soft keyboard opens after the focus change; once it has, bring this field above it (the view's own delayed work).
        if (gainFocus) ViewDelayedWork(this).schedule(ServerAddressEntry.KEYBOARD_SETTLE_MS) {
            if (isAttachedToWindow) requestRectangleOnScreen(Rect(0, 0, width, height))
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(density, density)
        val field = ControlsGeometry.textField(width / density, height / density)
        val corner = ControlsFactors.CORNER_DP
        paint.style = Paint.Style.FILL
        paint.color = ControlsPalette.partColor(ControlPart.FIELD, theme)
        canvas.drawRoundRect(0f, 0f, field.width, field.height, corner, corner, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = ControlsGeometry.OUTLINE_DP
        paint.color = ControlsPalette.partColor(ControlPart.FIELD_OUTLINE, theme)
        canvas.drawRoundRect(0f, 0f, field.width, field.height, corner, corner, paint)
        canvas.restore()
        super.onDraw(canvas)
    }
}

/**
 * The intent a press reports. An Add press carries the text typed in the server row that has focus, so the press saves
 * that text first, the way Done does, in whichever row it is.
 */
internal fun pressIntent(intent: ScreenIntent, pressed: View): ScreenIntent {
    if (intent !is ScreenIntent.AddServerAddress) return intent
    val field = pressed.rootView.findFocus() as? TextEntryView ?: return intent
    val row = (0 until intent.index).firstOrNull { serverRowKey(it) == field.entryKey } ?: return intent
    return intent.copy(typed = field.text.toString(), typedRow = row)
}

/** The entry of [key] under [root], or null when none is drawn. */
internal fun findEntry(root: View, key: String): TextEntryView? {
    if (root is TextEntryView && root.entryKey == key) return root
    val group = root as? ViewGroup ?: return null
    for (i in 0 until group.childCount) findEntry(group.getChildAt(i), key)?.let { return it }
    return null
}

/**
 * The view for a value node. A node with no key stays the display-only field; a node with a key is
 * a real text input that reports its text as a setting under that key.
 */
internal fun fieldView(
    context: Context,
    node: ValueField,
    theme: Theme,
    onIntent: (ScreenIntent) -> Unit,
): View {
    val key = node.entryKey ?: return valueFieldView(context, node, theme)
    return TextEntryView(context, theme, node, key, onIntent)
}

/** Every text entry under [root], in drawing order. */
internal fun textEntries(root: View): List<TextEntryView> {
    if (root is TextEntryView) return listOf(root)
    val group = root as? ViewGroup ?: return emptyList()
    return (0 until group.childCount).flatMap { textEntries(group.getChildAt(it)) }
}
