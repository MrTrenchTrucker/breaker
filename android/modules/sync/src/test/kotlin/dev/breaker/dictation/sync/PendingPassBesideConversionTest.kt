package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.port.RecordKeys
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The drain's own pass keeps its way with rows that are set aside, while the walk before a password
 * change counts or stops at them.
 */
class PendingPassBesideConversionTest {

    /** A port that cannot convert the ids in [refused] and counts how often it is asked why. */
    private class AskCountingKeys(private val inner: FakeRecordKeys, private val refused: Set<String>) :
        RecordKeys by inner {
        var asked = 0

        override fun convertSealed(clientId: String, sealedBox: ByteArray): SealedRecord? {
            val answer = inner.convertSealed(clientId, sealedBox)
            return if (clientId in refused) null else answer
        }

        override fun sealedConvertible(sealedBox: ByteArray): Boolean? {
            asked++
            return false
        }
    }

    private fun rig(): PendingRig {
        val rig = PendingRig()
        rig.fake.version = 2
        return rig
    }

    private fun row(n: Int): String = pendingRow(clientId(n), boxText(n))

    private fun ids(vararg n: Int): List<String> = n.map { clientId(it) }

    private fun refusal(status: Int) = PermanentRefusalException(status, "refused")

    @Test
    fun `the ordinary pass goes past every row that is set aside and asks no question`() {
        val rig = rig()
        val body = pendingList(listOf(row(1), row(2), row(3), row(4), row(5), "5"))
        rig.answerOverride = { PullTransportResult.Answered(200, body) }
        rig.uploader.thenThrow(refusal(400))
        rig.uploader.thenThrow(refusal(413))
        rig.uploader.thenThrow(refusal(409))
        val keys = AskCountingKeys(rig.fake, setOf(clientId(1)))
        val conversion = PendingConversion(rig.pending, rig.database, rig.uploader, keys)

        conversion.pass()

        assertEquals("android_sync: every other row is tried", ids(2, 3, 4, 5), rig.uploadedIds())
        assertEquals("android_sync: converted", 1, conversion.counts.converted)
        assertEquals("android_sync: unconvertible", 1, conversion.counts.unconvertible)
        assertEquals("android_sync: failed", 3, conversion.counts.failed)
        assertEquals("android_sync: skipped", 1, conversion.counts.skipped)
        assertEquals("android_sync: the port is asked nothing", 0, keys.asked)
    }

    @Test
    fun `the ordinary pass stops at a rate limit and keeps its wait`() {
        val rig = rig()
        rig.ids = listOf(1, 2)
        rig.uploader.thenThrow(PermanentRefusalException(429, "rate limited", retryAfterSeconds = 7))
        val conversion = PendingConversion(rig.pending, rig.database, rig.uploader, rig.fake)

        conversion.pass()

        assertEquals("android_sync: no later upload", ids(1), rig.uploadedIds())
        assertEquals("android_sync: the wait", 7, conversion.counts.retryAfterSeconds)
    }
}
