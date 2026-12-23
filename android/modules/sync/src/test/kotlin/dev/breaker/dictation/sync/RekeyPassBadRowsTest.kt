package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.port.RecordKeys
import org.junit.Assert.assertEquals
import org.junit.Test

/** The re-seal pass with rows the port cannot seal, a network that goes away and the walk after it. */
class RekeyPassBadRowsTest {

    /** A port that cannot seal the ids in [refused] while [refusing] is true. */
    private class SomeRefused(private val inner: FakeRecordKeys, private val refused: Set<String>) :
        RecordKeys by inner {
        var refusing = true

        override fun reseal(clientId: String, keyVersion: Int, encrypted: String): SealedRecord? {
            val answer = inner.reseal(clientId, keyVersion, encrypted)
            return if (refusing && clientId in refused) null else answer
        }
    }

    private fun oldRows(ids: IntRange): List<String> =
        ids.map { migrationLive(clientId(it), it.toLong(), 1, "frame-old") }

    /** A failure here means rows the port cannot seal use up the bound and hide the rows behind them. */
    @Test
    fun `rows that cannot be sealed do not hide the good rows behind them`() {
        val bad = (1..60).map { clientId(it) }.toSet()
        val rig = MigrationRig { SomeRefused(it, bad) }
        rig.fake.version = 2
        rig.items = oldRows(1..63)

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: the good rows converted, the bad rows left", RekeyPassCounts(3, 60), counts)
        assertEquals("sync: rekeyPass: the good rows are sent", (61..63).map { clientId(it) }, rig.uploadedIds())
        assertEquals("sync: rekeyPass: each row is asked once", (1..63).map { clientId(it) }, rig.resealedIds())
    }

    /** A failure here means the bound on sent rows is lost, or the second pass does not finish the rest. */
    @Test
    fun `good rows beyond the bound of one pass go in the next pass`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = CountingUploader()
        // The first listing holds every row; the second holds the rows the first pass did not send.
        val transport = ScriptedPullTransport { n ->
            val rows = if (n == 0) oldRows(1..70) else oldRows(51..70)
            PullTransportResult.Answered(200, migrationPage(rows, "n$n"))
        }
        val migration = RecordMigration(transport, RecordingQueueProbe(), uploader, keys)

        assertEquals("sync: rekeyPass: the bound is sent, the rest is left", RekeyPassCounts(50, 20), migration.rekeyPass())
        assertEquals("sync: rekeyPass: the rest is sent", RekeyPassCounts(20, 0), migration.rekeyPass())
        assertEquals("sync: rekeyPass: every row sent once", (1..70).map { clientId(it) }, uploader.pushes.map { it.clientId })
    }

    /** A failure here means a sent row is sent again after the network went away, or the rest is not sent. */
    @Test
    fun `after the network goes away the next pass sends the rest only`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = CountingUploader()
        uploader.script(UploadOutcome.CONFIRMED, UploadOutcome.CONFIRMED, UploadOutcome.UNREACHABLE)
        // The second listing holds the rows the server did not take.
        val transport = ScriptedPullTransport { n ->
            val rows = if (n == 0) oldRows(1..5) else oldRows(3..5)
            PullTransportResult.Answered(200, migrationPage(rows, "n$n"))
        }
        val migration = RecordMigration(transport, RecordingQueueProbe(), uploader, keys)

        assertEquals("sync: rekeyPass: the rows sent before the network went", RekeyPassCounts(2, 3), migration.rekeyPass())
        assertEquals("sync: rekeyPass: the rest", RekeyPassCounts(3, 0), migration.rekeyPass())
        assertEquals(
            "sync: rekeyPass: the row that did not arrive is sent again, the taken ones are not",
            listOf(1, 2, 3, 3, 4, 5).map { clientId(it) },
            uploader.pushes.map { it.clientId },
        )
    }

    /** A failure here means a finished ordinary walk stays finished when a rekey pass meets eligible rows. */
    @Test
    fun `a rekey pass with rows left makes the next drain walk again`() {
        lateinit var port: SomeRefused
        val rig = MigrationRig { SomeRefused(it, setOf(clientId(1))).also { made -> port = made } }
        rig.fake.version = 2
        rig.items = oldRows(1..1)
        rig.drain()
        val done = rig.transport.requests.size
        rig.drain()
        assertEquals("sync: rekeyPass: the walk is done", 1, rig.transport.requests.size - done)

        assertEquals("sync: rekeyPass: the row is left", RekeyPassCounts(0, 1), rig.service.finishRekeyPass())
        port.refusing = false
        val before = rig.transport.requests.size
        rig.drain()

        assertEquals("sync: rekeyPass: the pull's request and the listing", 2, rig.transport.requests.size - before)
        assertEquals("sync: rekeyPass: the drain sends the row", listOf(clientId(1)), rig.uploadedIds())
    }

    /** A failure here means the answer of a pass can carry an id or a text. */
    @Test
    fun `the numbers carry no text`() {
        assertEquals(
            "sync: rekeyPass: the answer holds numbers only",
            listOf("int", "int"),
            RekeyPassCounts::class.java.declaredFields.filter { !it.isSynthetic }.map { it.type.name },
        )
    }
}
