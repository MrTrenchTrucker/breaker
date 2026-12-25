package dev.breaker.dictation.ui.render

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import dev.breaker.dictation.ui.screen.howitworks.PictureKind
import dev.breaker.dictation.ui.screen.howitworks.pictureHeightPx
import dev.breaker.dictation.ui.screen.howitworks.pictureKind
import dev.breaker.dictation.ui.screen.howitworks.pictureWidthPx
import dev.breaker.shared.infopages.InfoSection
import java.nio.ByteBuffer

/**
 * Puts the picture of every section that has one into its slot of a rendered tree.
 *
 * [id] gives the slot's id from the section's id, [bytesOf] the PNG bytes from the picture's name, and [animationOf]
 * the GIF bytes, or null when the picture has no GIF. The GIF plays when [animationsOn]; the PNG stands in for a GIF
 * that is missing, not wanted or not readable. PNG bytes that are not a picture leave no slot behind.
 */
internal fun placePictures(
    root: View,
    sections: List<InfoSection>,
    id: (String) -> String,
    bytesOf: (String) -> ByteArray,
    animationOf: (String) -> ByteArray?,
    animationsOn: Boolean,
) {
    for (section in sections) {
        val name = section.picture ?: continue
        val slot = findTagged(root, id(section.id)) ?: continue
        val parent = slot.parent as? ViewGroup ?: continue
        val index = parent.indexOfChild(slot)
        parent.removeViewAt(index)
        val picture = PictureView(slot.context)
        val moving = movingOf(name, animationOf, animationsOn)
        if (moving != null) {
            picture.setImageDrawable(moving)
            moving.start()
        } else {
            val bytes = bytesOf(name)
            picture.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue)
        }
        picture.contentDescription = section.alt
        picture.adjustViewBounds = true
        picture.tag = slot.tag
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.gravity = Gravity.CENTER_HORIZONTAL
        parent.addView(picture, index, params)
    }
}

/** The GIF of the picture [name], or null when the PNG is to be shown. */
private fun movingOf(name: String, animationOf: (String) -> ByteArray?, animationsOn: Boolean): AnimatedImageDrawable? {
    // A GIF can be more than a megabyte, so it is read only when it may play.
    val bytes = if (animationsOn) animationOf(name) else null
    return when (pictureKind(bytes != null, animationsOn)) {
        PictureKind.GIF -> bytes?.let(::gifOf)
        PictureKind.PNG -> null
    }
}

/**
 * The GIF in [bytes], ready to play, or null when the platform cannot decode it or finds a still picture in it.
 *
 * The platform marks the call for a worker thread, and a view belongs to the main thread, so it stays out of the view
 * class. It runs where the PNG is decoded; the platform decodes the frames after the first on a thread of its own.
 */
private fun gifOf(bytes: ByteArray): AnimatedImageDrawable? = try {
    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) as? AnimatedImageDrawable
} catch (failure: Exception) {
    null
}

/**
 * An image as wide as the width rule says for the column it is measured in, its height from its own proportion. A
 * picture that moves plays only while the view is in a window.
 */
private class PictureView(context: Context) : ImageView(context) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (drawable as? Animatable)?.start()
    }

    override fun onDetachedFromWindow() {
        (drawable as? Animatable)?.stop()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val source = drawable
        if (source == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val wide = pictureWidthPx(View.MeasureSpec.getSize(widthMeasureSpec), resources.displayMetrics.density)
        setMeasuredDimension(wide, pictureHeightPx(wide, source.intrinsicWidth, source.intrinsicHeight))
    }
}
