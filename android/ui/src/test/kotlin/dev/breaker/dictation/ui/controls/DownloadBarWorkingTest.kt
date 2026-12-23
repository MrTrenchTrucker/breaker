package dev.breaker.dictation.ui.controls

import dev.breaker.dictation.ui.gate.MAIN_SOURCES
import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The working state of the download bar: a short piece that moves along an empty track, for work
 * whose amount done is not known. Its numbers are checked by calling the plain math. The view needs a
 * device, so what it does with those numbers is read from its source with comments, literal text and
 * spaces removed. The last tests hold the other states of the bar, which the download pages show.
 */
class DownloadBarWorkingTest {

    private val track = 380f
    private val pass = DownloadBarMath.WORKING_PASS_MS

    private fun flat(text: String): String = withoutCommentsAndStrings(text).replace(Regex("""\s+"""), "")

    private val barFile = "render/controls/DownloadBarView.kt"
    private val hostFile = "screen/training/TrainingHostView.kt"

    private fun moving(elapsedMs: Long): WorkingPiece = DownloadBarMath.workingPiece(track, elapsedMs, true)

    /** The named problems with how the view in [text] keeps and draws the working state. */
    private fun workingProblems(text: String): List<String> {
        val code = flat(text)
        return listOfNotNull(
            "a second call restarts the movement".takeUnless {
                code.contains("funsetWorking(){if(workingSince==null)workingSince=SystemClock.uptimeMillis()invalidate()}")
            },
            "the start of the working state is written outside its three setters".takeUnless {
                Regex("""workingSince=(?!=)""").findAll(code).count() == 3
            },
            "the working state draws more than its piece".takeUnless {
                code.contains("if(since!=null){drawWorkingPiece(canvas,w,h,since)}elseif(fillWidth>0f){")
            },
            "the piece is not placed by the time since the state began".takeUnless {
                code.contains("valelapsed=SystemClock.uptimeMillis()-sincevalpiece=DownloadBarMath.workingPiece(w,elapsed,ValueAnimator.areAnimatorsEnabled())")
            },
        )
    }

    private fun replaceOnce(text: String, old: String, new: String): String {
        assertEquals("the text to change is not in the source exactly once: $old", 1, text.split(old).size - 1)
        return text.replace(old, new)
    }

    @Test
    fun `the moving piece never covers more than a third of the track`() {
        for (elapsed in 0L..(3 * pass) step 7L) {
            val piece = moving(elapsed)
            val covered = piece.rightDp - piece.leftDp
            assertTrue("the piece covers $covered of $track at $elapsed ms", covered >= 0f && covered <= track / 3f)
            assertTrue("the piece leaves the track at $elapsed ms: $piece", piece.leftDp >= 0f && piece.rightDp <= track)
        }
    }

    @Test
    fun `the whole piece is a quarter of the track`() {
        val piece = moving(pass / 2)
        assertEquals(track / 4f, piece.rightDp - piece.leftDp, 0.01f)
    }

    @Test
    fun `the piece shows within a tenth of a second and moves from left to right`() {
        assertTrue("nothing shows after a tenth of a second", moving(100L).rightDp > 0f)
        for (elapsed in 0L until pass - 50L step 50L) {
            val before = moving(elapsed)
            val after = moving(elapsed + 50L)
            assertTrue("the piece does not move right at $elapsed ms: $before then $after", after.leftDp + after.rightDp > before.leftDp + before.rightDp)
        }
    }

    @Test
    fun `the piece starts again after one pass`() {
        for (elapsed in listOf(1L, 400L, 900L, pass - 1L)) {
            assertEquals("the second pass differs at $elapsed ms", moving(elapsed), moving(elapsed + pass))
        }
        assertTrue("the end of a pass is not right of the next start", moving(pass - 1L).leftDp > moving(pass + 100L).rightDp)
    }

    @Test
    fun `with animations off the piece stands in the middle at any time`() {
        val first = DownloadBarMath.workingPiece(track, 0L, false)
        for (elapsed in listOf(1L, 700L, pass, 3_600_000L)) {
            assertEquals("the piece moved at $elapsed ms", first, DownloadBarMath.workingPiece(track, elapsed, false))
        }
        assertEquals("the piece is not in the middle", first.leftDp, track - first.rightDp, 0.01f)
        assertTrue("the piece touches the left edge: $first", first.leftDp > track / 4f)
        assertEquals("the piece is not short", track / 4f, first.rightDp - first.leftDp, 0.01f)
    }

    @Test
    fun `a track with no width has no piece`() {
        for (width in listOf(0f, -5f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals("a piece on a track of $width", WorkingPiece(0f, 0f), DownloadBarMath.workingPiece(width, 500L, true))
        }
    }

    @Test
    fun `the view keeps the start of the working state and draws only the piece`() {
        assertEquals("the working state of the view", emptyList<String>(), workingProblems(mainSourceOf(barFile)))
    }

    @Test
    fun `a view that restarts the movement or fills the track is reported`() {
        val real = mainSourceOf(barFile)
        val restarted = workingProblems(replaceOnce(real, "if (workingSince == null) workingSince", "workingSince"))
        assertTrue("a restart on each call: $restarted", restarted.any { it.contains("restarts the movement") })
        val attached = workingProblems(replaceOnce(real, "attachedAt = SystemClock.uptimeMillis()", "attachedAt = SystemClock.uptimeMillis()\n        workingSince = attachedAt"))
        assertTrue("a restart on attach: $attached", attached.any { it.contains("outside its three setters") })
        val filled = workingProblems(replaceOnce(real, "} else if (fillWidth > 0f) {", "}\n        if (fillWidth > 0f) {"))
        assertTrue("a fill under the piece: $filled", filled.any { it.contains("more than its piece") })
    }

    @Test
    fun `the training page alone shows the working state and never the full checking bar`() {
        val callers = MAIN_SOURCES.filter { (_, text) -> flat(text).contains(".setWorking()") }.map { it.first }
        assertEquals("the files that show the working state", listOf(hostFile), callers)
        assertTrue("the training page shows the full checking bar", !flat(mainSourceOf(hostFile)).contains("setChecking("))
        assertTrue(
            "the training page does not keep one bar across its redraws",
            flat(mainSourceOf(hostFile)).contains("privatevalprogressBar:DownloadBarView=DownloadBarView(context,theme)"),
        )
    }

    @Test
    fun `the checking bar, a known amount and an unknown total keep their full or part fill`() {
        assertEquals(1f, DownloadBarMath.fillFraction(3, 100, true), 0f)
        assertEquals(1f, DownloadBarMath.fillFraction(7, 0, false), 0f)
        assertEquals(0.5f, DownloadBarMath.fillFraction(50, 100, false), 0f)
        val bar = flat(mainSourceOf(barFile))
        assertTrue("setChecking changed", bar.contains("funsetChecking(){checking=trueworkingSince=nullinvalidate()}"))
        assertTrue(
            "setProgress changed",
            bar.contains("this.doneMb=doneMbthis.totalMb=totalMbchecking=falseworkingSince=nullinvalidate()}"),
        )
        assertTrue("the fill is not read from the three numbers", bar.contains("valfillWidth=w*DownloadBarMath.fillFraction(doneMb,totalMb,checking)"))
        assertTrue(
            "the fill and its stripes changed",
            bar.contains(
                "elseif(fillWidth>0f){rect.set(0f,0f,fillWidth,h)paint.color=theme.color(PaletteSlot.PRIMARY).argb" +
                    "canvas.drawRoundRect(rect,corner,corner,paint)clip.reset()clip.addRoundRect(rect,corner,corner,Path.Direction.CW)" +
                    "canvas.save()canvas.clipPath(clip)drawStripes(canvas,fillWidth,offset)canvas.restore()}",
            ),
        )
    }

    @Test
    fun `the first-run page and the settings page keep their checking and progress calls`() {
        val firstRun = flat(mainSourceOf("render/FirstRunDownloadPage.kt"))
        assertTrue("the first-run progress bar", firstRun.contains("bar.setProgress(download.doneMb,download.totalMb)"))
        assertTrue("the first-run checking bar", firstRun.contains("bar.setChecking()"))
        val settings = flat(mainSourceOf("render/SettingsHostView.kt"))
        for (call in listOf("downloadBar.setProgress(doneMb,totalMb)", "downloadBar.setProgress(0,0)", "downloadBar.setChecking()")) {
            assertTrue("the settings page lost $call", settings.contains(call))
        }
    }
}
