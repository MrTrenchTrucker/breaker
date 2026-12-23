package dev.breaker.dictation.ui.render

import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout

/**
 * Places [view] in the slot tagged [id] of a rendered tree. The slot is taken out of its column and the view
 * takes its place, centred across the width and keeping its own height. A redraw renders a new tree, so the
 * view is taken out of its previous parent first.
 */
internal fun placeInSlot(root: View, view: View, id: String) {
    val slot = findTagged(root, id) ?: return
    val parent = slot.parent as? ViewGroup ?: return
    val index = parent.indexOfChild(slot)
    (view.parent as? ViewGroup)?.removeView(view)
    view.tag = id
    view.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { gravity = Gravity.CENTER_HORIZONTAL }
    parent.removeViewAt(index)
    parent.addView(view, index)
}

/**
 * Scrolls the view tagged [id] under [root] into view once [root] is laid out: before the layout a view just drawn has
 * no size and no place to scroll to. A view taller than the page shows its top.
 */
internal fun revealOnceLaidOut(root: View, id: String) {
    root.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() {
            root.viewTreeObserver.removeOnGlobalLayoutListener(this)
            val view = findTagged(root, id) ?: return
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        }
    })
}
