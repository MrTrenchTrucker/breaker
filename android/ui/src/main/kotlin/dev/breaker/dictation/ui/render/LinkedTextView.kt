package dev.breaker.dictation.ui.render

import android.content.Context
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/*
 * A run of text with one link in it, drawn as one wrapping text view.
 *
 * Only the linked characters take a tap; a tap beside them does nothing. A screen reader clicks the
 * whole text and not a word in it, so that click reports the link too.
 */

/** The characters of [text] the link covers, or null when [start] and [length] do not name a run inside it. */
internal fun linkRange(text: String, start: Int, length: Int): IntRange? =
    if (start < 0 || length <= 0 || start > text.length - length) null else start until start + length

/** The view for [node]: its text in the body role, with its link when the range is good and as plain text when it is not. */
internal fun linkedTextView(context: Context, node: LinkedText, theme: Theme, onIntent: (ScreenIntent) -> Unit): View =
    TextView(context).apply {
        setTextAppearance(appearanceOf(TypeRole.BODY))
        typeface = typefaceOf(TypeRole.BODY, theme)
        setTextColor(theme.color(node.color).argb)
        val range = linkRange(node.text, node.linkStart, node.linkLength)
        if (range == null) {
            text = node.text
        } else {
            val link = LinkSpan(theme.color(PaletteSlot.ACCENT).argb) { onIntent(node.intent) }
            text = SpannableString(node.text).apply {
                setSpan(link, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = theme.color(PaletteSlot.SURFACE).argb
            setAccessibilityDelegate(LinkClick { onIntent(node.intent) })
        }
    }

/** The link: underlined in [colour], and a tap on it calls [report]. */
private class LinkSpan(private val colour: Int, private val report: () -> Unit) : ClickableSpan() {
    override fun onClick(widget: View) = report()

    override fun updateDrawState(paint: TextPaint) {
        paint.color = colour
        paint.isUnderlineText = true
    }
}

/** Gives the click of a screen reader on the whole text to the link; every other action stays the view's own. */
private class LinkClick(private val report: () -> Unit) : View.AccessibilityDelegate() {
    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
        if (action != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(host, action, args)
        report()
        return true
    }
}
