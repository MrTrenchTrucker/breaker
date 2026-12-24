package dev.breaker.dictation.ui.screen.howitworks

import org.junit.Assert.assertEquals
import org.junit.Test

/* The size of a picture of the How it works page: never more than the column, never more than its greatest width. */
class PictureWidthTest {

    @Test
    fun `a wide column gives the greatest width`() {
        assertEquals(576, pictureWidthPx(1000, 2f))
        assertEquals(756, pictureWidthPx(2000, 2.625f))
    }

    @Test
    fun `a narrow column gives the width of the column`() {
        assertEquals(400, pictureWidthPx(400, 2f))
        assertEquals(0, pictureWidthPx(0, 2f))
    }

    @Test
    fun `the height keeps the proportion of the picture`() {
        assertEquals(1280, pictureHeightPx(576, 1080, 2400))
        assertEquals(0, pictureHeightPx(576, 0, 2400))
    }
}
