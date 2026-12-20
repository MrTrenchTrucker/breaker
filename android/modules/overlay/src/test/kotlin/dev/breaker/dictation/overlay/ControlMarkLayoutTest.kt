package dev.breaker.dictation.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The place of the green check in its view. The centre of the check's art box lands on the centre of the view,
 * and the check is as wide as the layout's size at the phone's density.
 */
class ControlMarkLayoutTest {

    private val delta: Double = 0.001

    @Test
    fun `the centre of the check lands on the centre of the view`() {
        for ((width, height, density) in listOf(Triple(200, 120, 2f), Triple(360, 90, 3f), Triple(100, 100, 1f))) {
            val p = ControlMarkLayout.placement(width, height, density)
            val centreX: Double = (p.translateX + ArtMetrics.CONTROL_BOX_LEFT * p.scale + ArtMetrics.CONTROL_BOX_WIDTH / 2f * p.scale).toDouble()
            val centreY: Double = (p.translateY + ArtMetrics.CONTROL_BOX_CENTRE_Y * p.scale).toDouble()
            assertEquals("overlay: the check centre is off the view centre in x for $width by $height", width / 2.0, centreX, delta)
            assertEquals("overlay: the check centre is off the view centre in y for $width by $height", height / 2.0, centreY, delta)
        }
    }

    @Test
    fun `the check is as wide as the layout size at the density`() {
        val p = ControlMarkLayout.placement(200, 120, 2f)
        val drawnWidth: Double = (p.right - p.left).toDouble()
        assertEquals("overlay: the check is not as wide as the size in dp times the density", ControlMarkLayout.SIZE_DP * 2f.toDouble(), drawnWidth, delta)
        assertEquals("overlay: the check does not start at the left of its centred slot", 44.0, p.left.toDouble(), delta)
        assertTrue("overlay: the check is not inside the view height", p.top >= 0f && p.bottom <= 120f)
    }
}
