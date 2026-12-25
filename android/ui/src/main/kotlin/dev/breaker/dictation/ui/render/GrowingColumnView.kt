package dev.breaker.dictation.ui.render

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.breaker.dictation.ui.screen.Label

/**
 * A column that draws [labels] one under the other and takes in one of them for each frame, through [viewOf].
 *
 * Laying out a text of hundreds of kilobytes in one go holds the app still; a label of a few thousand characters does
 * not. The column waits while it is in no window and goes on where it was, so it can be moved to a page drawn anew.
 */
internal class GrowingColumnView(
    context: Context,
    val labels: List<Label>,
    private val viewOf: (Label) -> View,
) : LinearLayout(context) {

    private val next = Runnable { addNext() }

    /** Whether [next] is on its way. */
    private var asked = false

    init {
        orientation = VERTICAL
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A move to another page within one frame finds the step still asked for, and there is never a second one.
        if (!asked) askNext()
    }

    private fun askNext() {
        asked = true
        postOnAnimation(next)
    }

    private fun addNext() {
        asked = false
        if (!isAttachedToWindow || childCount == labels.size) return
        addView(viewOf(labels[childCount]))
        askNext()
    }
}
