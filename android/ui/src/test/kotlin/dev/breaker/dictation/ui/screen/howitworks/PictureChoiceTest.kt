package dev.breaker.dictation.ui.screen.howitworks

import org.junit.Assert.assertEquals
import org.junit.Test

/* Which kind of a picture of the How it works page is shown: the GIF needs both a GIF and the phone's animations. */
class PictureChoiceTest {

    @Test
    fun `a picture with a GIF moves when animations are on`() {
        assertEquals(PictureKind.GIF, pictureKind(hasGif = true, animationsOn = true))
    }

    @Test
    fun `a picture with a GIF stands still when animations are off`() {
        assertEquals(PictureKind.PNG, pictureKind(hasGif = true, animationsOn = false))
    }

    @Test
    fun `a picture without a GIF stands still when animations are on`() {
        assertEquals(PictureKind.PNG, pictureKind(hasGif = false, animationsOn = true))
    }

    @Test
    fun `a picture without a GIF stands still when animations are off`() {
        assertEquals(PictureKind.PNG, pictureKind(hasGif = false, animationsOn = false))
    }
}
