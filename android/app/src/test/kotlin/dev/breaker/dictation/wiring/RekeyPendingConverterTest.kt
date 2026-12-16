package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.sync.RekeyPassCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RekeyPendingConverterTest {

    private val previousKey = DataEncryptionKey(ByteArray(32) { 3 })
    private val currentKeys = AccountKeys(DataEncryptionKey(ByteArray(32) { 4 }), BoxPrivateKey(ByteArray(32) { 5 }))

    /** Answers the scripted rounds in order, then the last one again; counts the rounds that ran. */
    private class ScriptedRounds(private val answers: List<RekeyPassCounts?>) {
        var calls = 0

        fun next(): RekeyPassCounts? {
            val answer = answers[minOf(calls, answers.size - 1)]
            calls += 1
            return answer
        }
    }

    /** Many rounds that each leave records behind, then one that finishes; a cap below the finish must answer false. */
    private fun manyRoundsThenDone(): List<RekeyPassCounts?> =
        List(199) { RekeyPassCounts(converted = 1, left = 1) } + RekeyPassCounts(converted = 1, left = 0)

    @Test
    fun `answers true when the first round leaves none`() {
        val rounds = ScriptedRounds(listOf(RekeyPassCounts(converted = 2, left = 0)))
        val converter = RekeyPendingConverter({ { rounds.next() } }, maxRounds = 3)

        assertTrue(converter.convertPending(previousKey, currentKeys))
        assertEquals(1, rounds.calls)
    }

    @Test
    fun `answers true when a later round leaves none`() {
        val rounds = ScriptedRounds(
            listOf(
                RekeyPassCounts(converted = 1, left = 4),
                RekeyPassCounts(converted = 1, left = 2),
                RekeyPassCounts(converted = 2, left = 0),
            ),
        )
        val converter = RekeyPendingConverter({ { rounds.next() } }, maxRounds = 3)

        assertTrue(converter.convertPending(previousKey, currentKeys))
        assertEquals(3, rounds.calls)
    }

    @Test
    fun `answers false and stops when a round converts nothing with records left`() {
        val rounds = ScriptedRounds(listOf(RekeyPassCounts(converted = 0, left = 5)))
        val converter = RekeyPendingConverter({ { rounds.next() } }, maxRounds = 20)

        assertFalse(converter.convertPending(previousKey, currentKeys))
        assertEquals(1, rounds.calls)
    }

    @Test
    fun `answers false after the max rounds with records still left`() {
        val rounds = ScriptedRounds(manyRoundsThenDone())
        val converter = RekeyPendingConverter({ { rounds.next() } }, maxRounds = 3)

        assertFalse(converter.convertPending(previousKey, currentKeys))
        assertEquals(3, rounds.calls)
    }

    @Test
    fun `the default is twenty rounds and then a silent false, with no throw`() {
        val rounds = ScriptedRounds(manyRoundsThenDone())
        val converter = RekeyPendingConverter({ { rounds.next() } })

        assertFalse(converter.convertPending(previousKey, currentKeys))
        assertEquals(20, rounds.calls)
    }

    @Test
    fun `answers false when the pass is not known now`() {
        val converter = RekeyPendingConverter({ null })

        assertFalse(converter.convertPending(previousKey, currentKeys))
    }

    @Test
    fun `answers false when a round answers null`() {
        val rounds = ScriptedRounds(listOf(null))
        val converter = RekeyPendingConverter({ { rounds.next() } }, maxRounds = 3)

        assertFalse(converter.convertPending(previousKey, currentKeys))
        assertEquals(1, rounds.calls)
    }
}
