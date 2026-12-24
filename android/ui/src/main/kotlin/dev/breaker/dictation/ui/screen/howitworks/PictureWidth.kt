package dev.breaker.dictation.ui.screen.howitworks

/** The greatest width of a picture of the page, in dp. */
private const val GREATEST_WIDTH_DP = 288

/** The width of a picture in pixels in a column of [columnPx] pixels: the greatest width, and never more than the column. */
internal fun pictureWidthPx(columnPx: Int, density: Float): Int =
    minOf(columnPx, (GREATEST_WIDTH_DP * density).toInt()).coerceAtLeast(0)

/** The height in pixels of a picture drawn [widthPx] wide, from the proportion of its source. */
internal fun pictureHeightPx(widthPx: Int, sourceWidth: Int, sourceHeight: Int): Int =
    if (sourceWidth > 0) widthPx * sourceHeight / sourceWidth else 0
