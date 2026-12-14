package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins what a tap on a tile that shows a failed take does: with the audio kept it asks the record gate and
 * then retries or says why not; with nothing kept the tap is not used, so the tile does what it always did.
 */
internal class TileTapRouteTest {

    private var retries: Int = 0
    private val said: MutableList<String> = ArrayList()
    private var asked: Int = 0

    private fun tap(kept: Boolean, refusal: String?): Boolean =
        retryTapUsed(kept, { asked += 1; refusal }, { said.add(it) }) { retries += 1 }

    @Test
    fun `a tap on a failed tile with a kept take retries`() {
        assertTrue("app: the tap is used", tap(kept = true, refusal = null))
        assertEquals("app: the kept take is sent again once", 1, retries)
        assertEquals("app: the gate was asked once", 1, asked)
        assertTrue("app: nothing is said when the gate allows", said.isEmpty())
    }

    @Test
    fun `a tap on a failed tile with nothing kept is not used`() {
        assertFalse("app: with nothing kept the tap goes on to open the launcher", tap(kept = false, refusal = null))
        assertEquals("app: nothing is sent", 0, retries)
        assertEquals("app: the gate is not asked when nothing is kept", 0, asked)
    }

    @Test
    fun `a refused retry says the gate sentence and sends nothing`() {
        assertTrue("app: a refused retry still uses the tap", tap(kept = true, refusal = ModelSentences.NO_MODEL))
        assertEquals("app: the gate sentence is shown", listOf(ModelSentences.NO_MODEL), said)
        assertEquals("app: nothing is sent while the gate refuses", 0, retries)
    }

    @Test
    fun `the retry lines are the two worded lines`() {
        assertEquals(
            "Sending to the server failed. Tap here to send your last recording again.",
            KeptSentences.KEPT,
        )
        assertEquals("Sending to the server failed. Your recording was too long to keep.", KeptSentences.TOO_LONG)
        assertNull("app: the retry lines are plain text, not formatted", Regex("[{}%]").find(KeptSentences.KEPT + KeptSentences.TOO_LONG))
        assertTrue("app: each line stays under 80 characters", KeptSentences.KEPT.length < 80 && KeptSentences.TOO_LONG.length < 80)
    }
}
