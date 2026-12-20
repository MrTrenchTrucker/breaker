package dev.breaker.dictation.overlay

/**
 * Where the green check is drawn in a view of a given size. The check is the send button of the app-screen
 * mic, drawn alone at a set width and centred in the view. Its art box is the one [ArtMetrics] gives for
 * the recording buttons, so the centre of the check lands on the centre of the view. This is plain Kotlin.
 */
internal object ControlMarkLayout {

    /** The width of the check in dp, which is also the height of the view that holds it. */
    const val SIZE_DP: Float = 56f

    /** Half the height of the check's path in art units: the path runs from 325.65 to 664.35 about its centre line. */
    private const val HALF_HEIGHT_UNITS: Float = 169.35f

    /** The placement of the check in a view [width] by [height] pixels, at [density] pixels per dp. */
    fun placement(width: Int, height: Int, density: Float): ControlPlacement {
        val side: Float = SIZE_DP * density
        val scale: Float = side / ArtMetrics.CONTROL_BOX_WIDTH
        val left: Float = (width - side) / 2f
        val halfHeight: Float = HALF_HEIGHT_UNITS * scale
        val top: Float = height / 2f - halfHeight
        return ControlPlacement(
            scale = scale,
            translateX = left - ArtMetrics.CONTROL_BOX_LEFT * scale,
            translateY = height / 2f - ArtMetrics.CONTROL_BOX_CENTRE_Y * scale,
            left = left,
            top = top,
            right = left + side,
            bottom = top + 2f * halfHeight,
        )
    }
}
