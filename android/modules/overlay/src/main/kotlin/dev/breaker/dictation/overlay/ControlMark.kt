package dev.breaker.dictation.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import dev.breaker.shared.tokens.ThemeMode
import dev.breaker.shared.tokens.TruckingTokens

/**
 * The green check of the app-screen mic, drawn alone. It is the send button of [ScreenMic] while the
 * mic records: the same path, the same primary colour and the same trim outline, drawn by the same
 * call. The view takes the width of its slot and centres the check in it.
 *
 * Made with [create]; call everything from the main (UI) looper.
 */
class ControlMark private constructor(private val view: ControlMarkView) {

    /** The Android view to place on a screen. */
    fun asView(): View = view

    /** Set the theme the check is drawn in. */
    fun setTheme(mode: ThemeMode) = view.setMarkTheme(mode)

    companion object {
        /**
         * Make the check.
         *
         * @param context any context.
         * @param theme the theme the check is first drawn in.
         */
        fun create(context: Context, theme: ThemeMode): ControlMark = ControlMark(ControlMarkView(context, theme))
    }
}

/** The view behind [ControlMark]: it draws the check with the tile's own drawing and the recording colours. */
internal class ControlMarkView(context: Context, private var theme: ThemeMode) : View(context) {

    private val density: Float = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val artDraw = TileArtDraw()

    /** Draws the check again in [mode]. */
    fun setMarkTheme(mode: ThemeMode) {
        theme = mode
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height: Int = (ControlMarkLayout.SIZE_DP * density).toInt()
        setMeasuredDimension(resolveSize(suggestedMinimumWidth, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val look = TileStyle.look(TileState.RECORDING, TruckingTokens.palette(theme))
        artDraw.drawControl(canvas, ControlMarkLayout.placement(width, height, density), paint, ControlArt.send, look)
    }
}
