package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the one-slot, in-memory keep of a failed take: what is kept, when it is replaced or dropped, that a
 * dropped array is overwritten with zeros, and that an array a retry is using is not zeroed under it.
 */
internal class KeptTakeTest {

    private var now: Long = 1_000L
    private var mode: SttMode = SttMode.AUTO
    private var modeThrows: Boolean = false

    private fun slot(maxSamples: Int = KeptTake.MAX_SAMPLES): KeptTake =
        KeptTake(
            nowMs = { now },
            mode = { if (modeThrows) throw IllegalStateException("settings") else mode },
            maxSamples = maxSamples,
        )

    private fun audio(size: Int = 8): FloatArray = FloatArray(size) { 0.5f }

    private fun isZero(a: FloatArray): Boolean = a.all { it == 0.0f }

    @Test
    fun `a kept take reports kept and hands out the same array`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        assertEquals("app: a kept take must read as kept", KeptState.KEPT, kept.state())
        assertSame("app: the retry must get the very array that was kept", a, kept.beginRetry())
    }

    @Test
    fun `nothing is kept before a take fails`() {
        val kept = slot()
        assertEquals("app: an empty slot must read as none", KeptState.NONE, kept.state())
        assertNull("app: an empty slot has nothing to retry", kept.beginRetry())
    }

    @Test
    fun `a second different take replaces the first and zeroes it`() {
        val kept = slot()
        val first = audio()
        val second = audio()
        kept.keep(first)
        kept.keep(second)
        assertTrue("app: the replaced take must be overwritten with zeros", isZero(first))
        assertSame("app: the newer take is the one kept", second, kept.beginRetry())
        assertTrue("app: the kept take must be left intact", second.all { it == 0.5f })
    }

    @Test
    fun `the same array offered again changes nothing and keeps the first time`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        now += 200_000L
        kept.keep(a)
        assertTrue("app: the same array must not be zeroed", a.all { it == 0.5f })
        now += 100_001L
        assertEquals("app: the age counts from the FIRST keep", KeptState.NONE, kept.state())
    }

    @Test
    fun `clear empties the slot and overwrites the audio with zeros`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        kept.clear()
        assertEquals("app: a cleared slot reads as none", KeptState.NONE, kept.state())
        assertTrue("app: a cleared take must be overwritten with zeros", isZero(a))
    }

    @Test
    fun `a take older than five minutes is dropped and zeroed`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        now += KeptTake.MAX_AGE_MS
        assertEquals("app: a take exactly five minutes old is still kept", KeptState.KEPT, kept.state())
        now += 1L
        assertEquals("app: a take older than five minutes is dropped", KeptState.NONE, kept.state())
        assertTrue("app: the expired take must be overwritten with zeros", isZero(a))
    }

    @Test
    fun `a changed routing mode drops the take`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        mode = SttMode.SERVER
        assertEquals("app: a take kept in Auto mode is dropped in Server mode", KeptState.NONE, kept.state())
        assertTrue("app: the dropped take must be overwritten with zeros", isZero(a))
    }

    @Test
    fun `a mode reader that throws drops the take`() {
        val kept = slot()
        kept.keep(audio())
        modeThrows = true
        assertEquals("app: an unreadable mode must not keep the audio", KeptState.NONE, kept.state())
    }

    @Test
    fun `a take over the limit is not kept and reads as too long`() {
        val kept = slot(maxSamples = 4)
        kept.keep(audio(5))
        assertEquals("app: an over-size take must read as too long", KeptState.TOO_LONG, kept.state())
        assertNull("app: an over-size take has nothing to retry", kept.beginRetry())
        kept.keep(audio(4))
        assertEquals("app: a take at the limit is kept", KeptState.KEPT, kept.state())
    }

    @Test
    fun `an empty array is not kept`() {
        val kept = slot()
        kept.keep(FloatArray(0))
        assertEquals("app: no audio, nothing to keep", KeptState.NONE, kept.state())
    }

    @Test
    fun `an array a retry is using is zeroed when the retry ends and not before`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        assertSame(a, kept.beginRetry())
        kept.clear()
        assertTrue("app: the array in use must not be zeroed under the retry", a.all { it == 0.5f })
        kept.endRetry()
        assertTrue("app: the array must be zeroed when the retry ends", isZero(a))
    }

    @Test
    fun `a retry that ends with the take still kept leaves it intact`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        kept.beginRetry()
        kept.endRetry()
        assertTrue("app: a failed retry must keep the same audio", a.all { it == 0.5f })
        assertEquals("app: the take is still kept", KeptState.KEPT, kept.state())
    }
}
