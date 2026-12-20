package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The level of a training take. The training capture is level-tapped, and the tap's feed reaches the training mic only
 * while a training take records. The rig puts the same tap and feed between the capture and the take that the training
 * screens build; the production line itself is pinned by TrainingLevelWiringGateTest. Real files in a temporary folder;
 * no thread.
 */
class TrainingLevelFeedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** A full meter window of samples at [level]: the meter gives exactly one update for it. */
    private fun window(level: Float): FloatArray = FloatArray(LevelMeter.SAMPLES_PER_UPDATE) { level }

    /** A rig with the level tap in place, opened and tapped, so a take is recording. */
    private fun recording(): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.root, levelsOnMic = true)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        return r
    }

    @Test
    fun `a level of the training take reaches the training mic while the take records`() {
        val r = recording()
        r.capture.frame(window(0.5f))
        r.main.drain()
        assertEquals("app: the training mic got no level for the window of the take", 1, r.mic.levels.size)
        assertTrue("app: the training level is outside the range from 0 to 1", r.mic.levels.single() in 0f..1f)
    }

    @Test
    fun `a level that arrives after the training take ended is dropped`() {
        val r = recording()
        r.capture.frame(window(0.5f))
        assertEquals("app: no level waited for the main thread", 1, r.main.pending)
        r.flow.micStop()
        r.main.drain()
        assertTrue("app: a level that arrived after the take ended reached the training mic", r.mic.levels.isEmpty())
    }
}
