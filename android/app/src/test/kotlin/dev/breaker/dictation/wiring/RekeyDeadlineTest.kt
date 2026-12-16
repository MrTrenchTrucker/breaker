package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.elapsedMillisNow
import dev.breaker.dictation.sync.RekeyPassCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The total deadline of the rekey finish, checked between rounds on an injected clock. The clock is a plain
 * variable or a scripted reading here. Whether the default clock is the monotonic one cannot be proved by a
 * behaviour test: the source gate in the gates folder pins that choice.
 */
class RekeyDeadlineTest {

    private val previousKey = DataEncryptionKey(ByteArray(32) { 3 })
    private val currentKeys = AccountKeys(DataEncryptionKey(ByteArray(32) { 4 }), BoxPrivateKey(ByteArray(32) { 5 }))

    /** A clock whose first reading is 0 (the start of the finish) and whose later readings are all [later]. */
    private fun clockReadingZeroThen(later: Long): () -> Long {
        var reads = 0
        return {
            reads += 1
            if (reads == 1) 0L else later
        }
    }

    @Test
    fun `the loop stops after the round that passes the deadline`() {
        var t = 0L
        var calls = 0
        val round: () -> RekeyPassCounts? = {
            calls += 1
            if (calls == 1) t += 31_000L
            RekeyPassCounts(converted = 1, left = 5)
        }
        val converter = RekeyPendingConverter({ round }, now = { t })

        val answer = converter.convertPending(previousKey, currentKeys)

        assertFalse("wiring: rekey deadline: after 31 s the answer is false", answer)
        assertEquals("wiring: rekey deadline: only round 1 runs once 31 s have passed", 1, calls)
    }

    @Test
    fun `a clock that never moves still stops at the twenty-round bound`() {
        var calls = 0
        val round: () -> RekeyPassCounts? = {
            calls += 1
            RekeyPassCounts(converted = 1, left = 5)
        }
        val converter = RekeyPendingConverter({ round }, now = { 0L })

        val answer = converter.convertPending(previousKey, currentKeys)

        assertFalse("wiring: rekey deadline: the bound answers false", answer)
        assertEquals("wiring: rekey deadline: twenty rounds run when the clock never moves", 20, calls)
    }

    @Test
    fun `the deadline constant is thirty seconds`() {
        assertEquals("wiring: rekey deadline: the finish deadline is 30 000 ms", 30_000L, REKEY_FINISH_DEADLINE_MS)
    }

    @Test
    fun `the deadline is checked before the pass is called`() {
        var calls = 0
        val round: () -> RekeyPassCounts? = {
            calls += 1
            RekeyPassCounts(converted = 1, left = 0)
        }
        val converter = RekeyPendingConverter({ round }, now = clockReadingZeroThen(31_000L))

        val answer = converter.convertPending(previousKey, currentKeys)

        assertFalse("wiring: rekey deadline: a deadline passed before round 1 answers false", answer)
        assertEquals("wiring: rekey deadline: the pass is not called after the deadline", 0, calls)
    }

    @Test
    fun `a reading of exactly thirty seconds stops before the pass`() {
        var calls = 0
        val round: () -> RekeyPassCounts? = {
            calls += 1
            RekeyPassCounts(converted = 1, left = 0)
        }
        val converter = RekeyPendingConverter({ round }, now = clockReadingZeroThen(30_000L))

        val answer = converter.convertPending(previousKey, currentKeys)

        assertFalse("wiring: rekey deadline: exactly 30 s is the deadline and answers false", answer)
        assertEquals("wiring: rekey deadline: exactly 30 s starts no round", 0, calls)
    }

    @Test
    fun `a reading of 29999 ms still lets the round run`() {
        var calls = 0
        val round: () -> RekeyPassCounts? = {
            calls += 1
            RekeyPassCounts(converted = 1, left = 0)
        }
        val converter = RekeyPendingConverter({ round }, now = clockReadingZeroThen(29_999L))

        val answer = converter.convertPending(previousKey, currentKeys)

        assertTrue("wiring: rekey deadline: 29 999 ms is inside the deadline and the round answers true", answer)
        assertEquals("wiring: rekey deadline: 29 999 ms lets round 1 run", 1, calls)
    }

    @Test
    fun `a finish done in round one still answers true when the clock never moves`() {
        var calls = 0
        val round: () -> RekeyPassCounts? = {
            calls += 1
            RekeyPassCounts(converted = 2, left = 0)
        }
        val converter = RekeyPendingConverter({ round }, now = { 0L })

        val answer = converter.convertPending(previousKey, currentKeys)

        assertTrue("wiring: rekey deadline: a finish with nothing left answers true", answer)
        assertEquals("wiring: rekey deadline: the finish that ends in round one runs one round", 1, calls)
    }

    @Test
    fun `the default clock does not run backwards`() {
        val first = elapsedMillisNow()
        val second = elapsedMillisNow()
        assertTrue("wiring: rekey deadline: two readings of the default clock are non-decreasing", second >= first)
    }
}
