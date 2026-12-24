package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import dev.breaker.dictation.ui.render.spaceDp
import dev.breaker.dictation.ui.render.touchTargetPx
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.shared.tokens.TruckingTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The size of the logo in the top bar and in the menu, and the rows it stands in. The picture is higher
 * than its row and reaches over it with its empty edges alone; the row, the bar and the menu's head keep
 * the height they had with the smaller logo. The numbers come from HomeGeometry and the design tokens;
 * how the two views read them is checked in the source text, because no JVM test can build a view.
 */
class HomeLogoSizeTest {
    private val art = mainSourceOf("render/BrandArtViews.kt")

    private val metrics = TruckingTokens.metrics
    private val touchDp: Float = metrics.minTouchTargetDp.toFloat()
    private val densities = listOf(1f, 1.5f, 2f, 2.625f, 3f, 3.5f, 4f)

    /** The picture is 1536 by 640 units: 146 are empty above the drawn part, 384 are drawn, and the capitals are 132 high. */
    private fun ofPicture(units: Float): Float = units * HomeGeometry.LOGO_H_DP / 640f

    private val logoWidthDp: Float = ofPicture(1536f)
    private val emptyAboveDp: Float = ofPicture(146f)
    private val drawnDp: Float = ofPicture(384f)
    private val capitalsDp: Float = ofPicture(132f) - 0.001f

    /** A failure means the logo is small again, or the menu shows it at another size than the top bar. */
    @Test
    fun `the logo has the larger size in the top bar and in the menu`() {
        assertEquals("home: the top logo expected 59.535 dp", 59.535f, HomeGeometry.LOGO_H_DP, 0.001f)
        assertEquals("home: the menu logo is as high as the top logo", HomeGeometry.LOGO_H_DP, HomeGeometry.DRAWER_LOGO_H_DP, 0f)
    }

    /** A failure means the logo makes the top row taller than the menu icon's touch target, so the page moves down. */
    @Test
    fun `the logo never makes the top row higher than the touch target`() {
        assertEquals("home: the touch target expected 48 dp", 48f, touchDp, 0f)
        for (density in densities) {
            val takenPx = (HomeGeometry.LOGO_H_DP * density).toInt() - (HomeGeometry.LOGO_RISE_DP * density).toInt()
            val rowPx = touchTargetPx(touchDp, density)
            assertTrue("home: the logo takes $takenPx px of a row of $rowPx px at density $density", takenPx <= rowPx)
        }
    }

    /** A failure means drawn lines reach over the row, or the picture reaches out of the gap above it. */
    @Test
    fun `only the empty edge reaches over the top row and it fits in the gap above`() {
        assertEquals("home: the rise is the empty edge", emptyAboveDp, HomeGeometry.LOGO_RISE_DP, 0.001f)
        assertTrue("home: the rise fits in the gutter", HomeGeometry.LOGO_RISE_DP <= metrics.gutterDp)
    }

    /** A failure means the menu's head is not as high as it was, so the menu rows move, or drawn lines leave the head. */
    @Test
    fun `the head of the menu keeps its height and holds the drawn part`() {
        val padDp = spaceDp(metrics, Space.L).toFloat()
        val headDp = 2 * padDp + HomeGeometry.DRAWER_LOGO_ROOM_DP
        assertEquals("home: the menu head expected 77.333 dp", 77.333f, headDp, 0.001f)
        val overDp = (HomeGeometry.DRAWER_LOGO_H_DP - HomeGeometry.DRAWER_LOGO_ROOM_DP) / 2
        assertTrue("home: the logo stays inside the head", overDp <= padDp)
        val drawnTopDp = padDp - overDp + emptyAboveDp
        assertTrue("home: the space above the drawn part", drawnTopDp >= capitalsDp)
        assertTrue("home: the space from the drawn part to the rule", headDp - drawnTopDp - drawnDp >= capitalsDp)
    }

    /** A failure means the logo comes too near to the menu icon, the accent rule or the top of the screen. */
    @Test
    fun `the logo keeps the height of its capitals free on every side of the top bar`() {
        for (screenDp in listOf(320f, 360f, 411f)) {
            val betweenDp = screenDp - 2 * metrics.gutterDp - 2 * touchDp
            val sideDp = (betweenDp - logoWidthDp) / 2
            assertTrue("home: at $screenDp dp the logo is $sideDp dp from the menu icon", sideDp >= capitalsDp)
        }
        assertTrue("home: the space above the drawn part", metrics.gutterDp >= capitalsDp)
        assertTrue("home: the space from the drawn part to the accent rule", touchDp - drawnDp >= capitalsDp)
    }

    /** The words of [text] with its comments taken out and every run of whitespace made into one space. */
    private fun flat(text: String): String = withoutComments(text).replace(Regex("""\s+"""), " ")

    private val density = "context.resources.displayMetrics.density).toInt()"
    private val nameChoice = "val dark = theme.mode == ThemeMode.DARK val name = if (dark) \"breaker_logo_dark\" else \"breaker_logo_light\""

    /** The picture has a filled ground. Lightened in the dark and multiplied in the light it falls into the menu's surface. */
    private val blendChoice = "val blend = if (dark) BlendMode.LIGHTEN else BlendMode.MULTIPLY setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { blendMode = blend })"
    private val menuMargins = "LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, high).apply { topMargin = (room - high) shr 1 bottomMargin = room - high - topMargin }"

    /** What is wrong with the two logo views in [text]: the picture, the size, the margins and the blend of each. */
    private fun problems(text: String): List<String> {
        val code = flat(text)
        val top = code.substringAfter("fun topBarLogo(", "").substringBefore("fun drawerLogo(", "")
        val menu = code.substringAfter("fun drawerLogo(", "").substringBefore("class MicArtDrawable(", "")
        val placing = code.substringAfter("fun applyBrandArt(", "")
        val topPlace = placing.substringAfter("HomeNodeIds.TOP_BAR_WORD", "").substringBefore("HomeNodeIds.DRAWER_WORD", "")
        val menuPlace = placing.substringAfter("HomeNodeIds.DRAWER_WORD", "").substringBefore("HomeNodeIds.STRIPES", "")
        return listOfNotNull(
            "the top logo's picture".takeUnless { nameChoice in top },
            "the menu logo's picture".takeUnless { nameChoice in menu },
            "the top logo's height".takeUnless { "(HomeGeometry.LOGO_H_DP * $density" in top },
            "the top logo's rise".takeUnless { "topMargin = -(HomeGeometry.LOGO_RISE_DP * $density" in top },
            "the menu logo's height".takeUnless { "val high = (HomeGeometry.DRAWER_LOGO_H_DP * $density" in menu },
            "the menu logo's room".takeUnless { "val room = (HomeGeometry.DRAWER_LOGO_ROOM_DP * $density" in menu && menuMargins in menu },
            "the menu logo's blend".takeUnless { blendChoice in menu },
            "a blend in the top bar".takeIf { "BlendMode" in top },
            "a logo that takes a tap".takeIf { "Click" in top + menu + topPlace + menuPlace },
            "a size that follows the font size".takeIf { "scaledDensity" in top + menu || "fontScale" in top + menu },
        )
    }

    /** [text] with [old] made into [new], first found after [start]; fails when [old] is not there. */
    private fun editedAfter(start: String, text: String, old: String, new: String): String {
        val at = text.indexOf(start)
        assertTrue("home: the place is not in the source: $start", at >= 0)
        assertTrue("home: the text to change is not there: $old", text.indexOf(old, at) >= 0)
        return text.substring(0, at) + text.substring(at).replaceFirst(old, new)
    }

    private fun menuEdited(old: String, new: String): List<String> = problems(editedAfter("fun drawerLogo(", art, old, new))

    /** A failure means one of the two views shows the light picture in the dark, takes another size or follows the font size. */
    @Test
    fun `the menu chooses the picture and the size as the top bar does`() {
        assertEquals("home: the real views", emptyList<String>(), problems(art))
        assertEquals("home: the light picture in the dark", listOf("the menu logo's picture"), menuEdited("if (dark) \"breaker_logo_dark\"", "if (dark) \"breaker_logo_light\""))
        assertEquals("home: a margin left out", listOf("the menu logo's room"), menuEdited("bottomMargin = room - high - topMargin", ""))
        val font = menuEdited("displayMetrics.density", "displayMetrics.scaledDensity")
        assertEquals("home: a logo that grows with the font", listOf("the menu logo's height", "a size that follows the font size"), font)
    }

    /** A failure means the picture's filled ground shows as a box on the menu's surface. */
    @Test
    fun `the menu blends the picture's ground into its surface and the top bar does not blend`() {
        assertEquals("home: the real views", emptyList<String>(), problems(art))
        assertEquals("home: the two blends swapped", listOf("the menu logo's blend"), menuEdited("BlendMode.LIGHTEN else BlendMode.MULTIPLY", "BlendMode.MULTIPLY else BlendMode.LIGHTEN"))
        assertEquals("home: a blend that no layer takes", listOf("the menu logo's blend"), menuEdited("Paint().apply { blendMode = blend }", "null"))
    }

    /**
     * Drawn lines outside the row or the room can be cut by a view above; the empty edge can be cut unseen. So the
     * drawn part must lie inside both, to less than a pixel. A failure means a part of the logo may be missing.
     */
    @Test
    fun `the drawn part lies inside its row and its room, so nothing drawn is ever cut`() {
        for (density in densities) {
            val highPx = (HomeGeometry.LOGO_H_DP * density).toInt()
            val risePx = (HomeGeometry.LOGO_RISE_DP * density).toInt()
            val roomPx = (HomeGeometry.DRAWER_LOGO_ROOM_DP * density).toInt()
            val firstPx = highPx * 146f / 640f
            val lastPx = highPx * 530f / 640f
            assertTrue("home: the top of the logo is cut at density $density", firstPx - risePx > -1f)
            assertTrue("home: the foot of the logo is cut at density $density", lastPx - risePx <= touchTargetPx(touchDp, density))
            val menuTopPx = (roomPx - highPx) shr 1
            assertTrue("home: the top of the menu logo is cut at density $density", menuTopPx + firstPx >= 0f)
            assertTrue("home: the foot of the menu logo is cut at density $density", menuTopPx + lastPx <= roomPx)
        }
    }

    /** A failure means the logo reacts to a tap and could take the menu icon's. */
    @Test
    fun `the logo takes no tap`() {
        assertEquals("home: the real views", emptyList<String>(), problems(art))
        assertEquals("home: a logo that takes a tap", listOf("a logo that takes a tap"), menuEdited("adjustViewBounds = true", "adjustViewBounds = true\n        isClickable = true"))
    }
}
