package dev.breaker.dictation.ui.render

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.breaker.dictation.ui.screen.home.HomeGeometry

/**
 * Places the app's mic view in the slot tagged [id] of a rendered tree.
 *
 * The view takes the slot's width and the slot height in dp, so the mic is centred in the slot and
 * the rows around it share the height of the window. A redraw renders a new tree while the mic
 * still sits in the old one, so the mic is taken out of its old parent first. [density] turns the
 * slot height from dp into pixels.
 */
internal fun placeMicSlot(root: View, micView: View, id: String, usableHeightDp: Float, density: Float) {
    val slot = findTagged(root, id) ?: return
    val parent = slot.parent as? ViewGroup ?: return
    val index = parent.indexOfChild(slot)
    (micView.parent as? ViewGroup)?.removeView(micView)
    micView.tag = id
    // The mic measures to its own width, so the slot must centre it.
    micView.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        (HomeGeometry.slotHeightDp(usableHeightDp) * density).toInt(),
    ).apply { gravity = Gravity.CENTER_HORIZONTAL }
    parent.removeViewAt(index)
    parent.addView(micView, index)
}
