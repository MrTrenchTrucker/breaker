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
    private var address: String = "https://first.test"
    private var addressThrows: Boolean = false

    private fun slot(maxSamples: Int = KeptTake.MAX_SAMPLES): KeptTake =
        KeptTake(
            nowMs = { now },
            mode = { if (modeThrows) throw IllegalStateException("settings") else mode },
            maxSamples = maxSamples,
            serverAddress = { if (addressThrows) throw IllegalStateException("settings") else address },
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

    @Test
    fun `a retry that fails after a drop of its take is not kept again`() {
        val kept = slot()
        val a = audio()
        kept.keep(a)
        kept.beginRetry()
        kept.clear()
        kept.keep(a)
        kept.endRetry()
        assertEquals("app: a dropped take comes back", KeptState.NONE, kept.state())
        assertTrue("app: the array must be zeroed when the retry ends", isZero(a))
    }

    @Test
    fun `an account change drops the kept take and overwrites it`() {
        val kept = slot()
        val a = audio()
        kept.takeBegins()
        kept.keep(a)
        kept.accountChanged()
        assertTrue("app: the dropped array must be overwritten", isZero(a))
        assertEquals("app: another account is offered the take", KeptState.NONE, kept.state())
    }

    @Test
    fun `an account change while a take is being kept leaves nothing to offer`() {
        var change: () -> Unit = { }
        val kept = KeptTake(nowMs = { now }, mode = { change(); SttMode.AUTO })
        kept.takeBegins()
        change = { change = { }; kept.accountChanged() }
        kept.keep(audio())
        assertEquals("app: another account is offered the take", KeptState.NONE, kept.state())
        assertNull("app: another account can send the take", kept.beginRetry())
    }

    @Test
    fun `a too long take of the account before says nothing to the next one`() {
        val kept = slot(maxSamples = 4)
        kept.takeBegins()
        kept.accountChanged()
        kept.keep(audio(5))
        assertEquals("app: another account reads about the take", KeptState.NONE, kept.state())
    }

    @Test
    fun `a late failure of the account before takes nothing from the take of the next one`() {
        val kept = slot()
        val second = audio()
        kept.takeBegins()
        kept.takeEnds()
        kept.accountChanged()
        val other = Thread {
            kept.takeBegins()
            kept.takeEnds()
            kept.keep(second)
        }
        other.start()
        other.join(5_000L)
        kept.keep(audio())
        assertSame("app: the kept take is not the one of the account in use", second, kept.beginRetry())
    }

    /** A take of the server in use is kept, then somebody signs in at [signedInAt]; answers the slot and the audio. */
    private fun keptThenSignIn(signedInAt: String): Pair<KeptTake, FloatArray> {
        val kept = slot()
        val a = audio()
        kept.takeBegins()
        kept.keep(a)
        kept.signInAt(signedInAt)
        return kept to a
    }

    @Test
    fun `a sign-in at another server drops the kept take and overwrites it`() {
        val (kept, a) = keptThenSignIn("https://second.test")
        assertTrue("app: the dropped array must be overwritten", isZero(a))
        assertEquals("app: another server is offered the take", KeptState.NONE, kept.state())
        assertTrue("app: the take counts as one of the person in use", kept.accountLeft())
    }

    @Test
    fun `a sign-in at the same server written another way keeps the take`() {
        val (kept, a) = keptThenSignIn("HTTPS://First.test/")
        assertSame("app: the person lost their own take", a, kept.beginRetry())
        assertTrue("app: the kept take must be left intact", a.all { it == 0.5f })
    }

    @Test
    fun `a move of the address without a sign-in keeps the take`() {
        val kept = slot()
        kept.takeBegins()
        address = "https://second.test"
        assertEquals("app: a move of the address ended the running take", false, kept.accountLeft())
        kept.keep(audio())
        assertEquals("app: a move of the address dropped the take", KeptState.KEPT, kept.state())
    }

    @Test
    fun `a sign-in back at the first server does not bring a dropped take back`() {
        val kept = slot()
        kept.takeBegins()
        kept.signInAt("https://second.test")
        kept.signInAt("https://first.test")
        kept.keep(audio())
        assertEquals("app: a take went through a sign-in at another server", KeptState.NONE, kept.state())
    }

    @Test
    fun `a take begun after the sign-in is kept for the person who signed in`() {
        val kept = slot()
        kept.signInAt("https://first.test")
        kept.signInAt("https://second.test")
        address = "https://second.test"
        kept.takeBegins()
        kept.keep(audio())
        assertEquals("app: the take of the person in use is lost", KeptState.KEPT, kept.state())
    }

    @Test
    fun `a too long take of the first server says nothing after a sign-in at another`() {
        val kept = slot(maxSamples = 4)
        kept.takeBegins()
        kept.keep(audio(5))
        kept.signInAt("https://second.test")
        assertEquals("app: another person reads about the take", KeptState.NONE, kept.state())
    }

    @Test
    fun `a take whose address cannot be read ends at the next sign-in`() {
        val kept = slot()
        addressThrows = true
        kept.takeBegins()
        kept.keep(audio())
        assertEquals("app: the take must be kept until a sign-in", KeptState.KEPT, kept.state())
        kept.signInAt("https://first.test")
        assertEquals("app: a take of an unknown server is offered", KeptState.NONE, kept.state())
    }
}
