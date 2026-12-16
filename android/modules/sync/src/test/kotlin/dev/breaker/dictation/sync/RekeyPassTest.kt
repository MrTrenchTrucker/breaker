package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.shared.api.SyncPush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The on-demand re-seal pass, through [QueuedSyncService.finishRekeyPass]. The fakes and the rig are
 * the migration's own (see [MigrationRig]), so the pass sees a record as the drain's migration does.
 */
class RekeyPassTest {

    /** A port that refuses to re-seal one record and answers the double's frame for every other. */
    private class RefusingKeys(private val inner: FakeRecordKeys, private val refusedId: String) :
        RecordKeys by inner {
        override fun reseal(clientId: String, keyVersion: Int, encrypted: String): SealedRecord? {
            val answer = inner.reseal(clientId, keyVersion, encrypted)
            return if (clientId == refusedId) null else answer
        }
    }

    /** An uploader that asks finishRekeyPass once, from inside an upload that the drain makes. */
    private class AskingUploader : SyncUploader {
        lateinit var service: QueuedSyncService
        var asked = false
        var answer: RekeyPassCounts? = null

        override fun upload(push: SyncPush): UploadOutcome {
            if (!asked) {
                asked = true
                answer = service.finishRekeyPass()
            }
            return UploadOutcome.CONFIRMED
        }

        override fun delete(clientId: String): UploadOutcome = UploadOutcome.CONFIRMED
    }

    /** A failure here means the pass does not re-seal the two rows below the version, or miscounts them. */
    @Test
    fun `converts two rows below the version, counts two converted and none left`() {
        val rig = MigrationRig()
        rig.fake.version = 2
        rig.items = listOf(
            migrationLive(clientId(1), 1, 1, "frame-old"),
            migrationLive(clientId(2), 2, 1, "frame-old"),
        )

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: two converted, none left", RekeyPassCounts(2, 0), counts)
        assertEquals("sync: rekeyPass: two uploads", 2, rig.uploader.pushes.size)
    }

    /** A failure here means a queued row is re-sealed and sent, or is not counted as left. */
    @Test
    fun `a queued row is not uploaded and counts as left`() {
        val rig = MigrationRig()
        rig.fake.version = 2
        rig.items = listOf(migrationLive(clientId(5), 1, 1, "frame-old"))
        rig.service.enqueueDelete(clientId(5))

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: nothing converted, the queued row is left", RekeyPassCounts(0, 1), counts)
        assertEquals("sync: rekeyPass: the queued row is not uploaded", emptyList<String>(), rig.uploadedIds())
    }

    /** A failure here means a row the port cannot re-seal is not counted as left, or is counted as converted. */
    @Test
    fun `a row the port reseals to null counts as left`() {
        val rig = MigrationRig { RefusingKeys(it, clientId(1)) }
        rig.fake.version = 2
        rig.items = listOf(
            migrationLive(clientId(1), 1, 1, "frame-old"),
            migrationLive(clientId(2), 2, 1, "frame-old"),
        )

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: one converted, the refused row is left", RekeyPassCounts(1, 1), counts)
        assertEquals("sync: rekeyPass: only the other row is uploaded", listOf(clientId(2)), rig.uploadedIds())
    }

    /** A failure here means a deleted row or a row at the current version is counted or re-sealed. */
    @Test
    fun `a deleted row and a row at the current version are not counted`() {
        val rig = MigrationRig()
        rig.fake.version = 2
        rig.items = listOf(
            migrationDeleted(clientId(1), 1),
            migrationLive(clientId(2), 2, 2, "frame-now"),
            migrationLive(clientId(3), 3, 1, "frame-old"),
        )

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: only the version 1 row is eligible", RekeyPassCounts(1, 0), counts)
        assertEquals("sync: rekeyPass: only that row is re-sealed", listOf(clientId(3)), rig.resealedIds())
    }

    /** A failure here means an unreachable listing does not answer null, or uploads something. */
    @Test
    fun `a listing that is unreachable answers null and uploads nothing`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = CountingUploader()
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(),
            uploader = uploader,
            probe = ScriptedProbe(true),
            pullTransport = ScriptedPullTransport { PullTransportResult.Unreachable },
            recordKeys = keys,
        )

        assertNull("sync: rekeyPass: an unreachable listing is null", service.finishRekeyPass())
        assertEquals("sync: rekeyPass: nothing uploaded", emptyList<SyncPush>(), uploader.pushes)
    }

    /** A failure here means a key version below 1 gives a count, or the listing is asked at all. */
    @Test
    fun `key version 0 answers null and makes no listing`() {
        val keys = FakeRecordKeys()
        keys.version = 0
        val transport = ScriptedPullTransport { n ->
            PullTransportResult.Answered(200, migrationPage(listOf(migrationLive(clientId(1), 1, 1, "frame-old")), "n$n"))
        }
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(),
            uploader = CountingUploader(),
            probe = ScriptedProbe(true),
            pullTransport = transport,
            recordKeys = keys,
        )

        assertNull("sync: rekeyPass: key version 0 is null", service.finishRekeyPass())
        assertEquals("sync: rekeyPass: no listing at key version 0", 0, transport.requests.size)
    }

    /** A failure here means a second caller runs the pass while the drain holds the lock. */
    @Test
    fun `finishRekeyPass answers null while the drain lock is held by another call`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = AskingUploader()
        val transport = ScriptedPullTransport { n ->
            PullTransportResult.Answered(200, migrationPage(listOf(migrationLive(clientId(1), 1, 1, "frame-old")), "n$n"))
        }
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(),
            uploader = uploader,
            probe = ScriptedProbe(true),
            pullTransport = transport,
            pullSink = RecordingPullSink(),
            recordKeys = keys,
        )
        uploader.service = service

        service.pushPending()

        assertTrue("sync: rekeyPass: the drain's migration reached the uploader", uploader.asked)
        assertNull("sync: rekeyPass: the second caller gets null while the lock is held", uploader.answer)
    }

    /** A failure here means the pass goes past its 50 attempts, or the left count is not the rest. */
    @Test
    fun `sixty eligible rows convert fifty and leave ten`() {
        val rig = MigrationRig()
        rig.fake.version = 2
        rig.items = (1..60).map { migrationLive(clientId(it), it.toLong(), 1, "frame-old") }

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: fifty converted, ten left", RekeyPassCounts(50, 10), counts)
        assertEquals("sync: rekeyPass: fifty uploads", 50, rig.uploader.pushes.size)
    }

    /** A failure here means a service with no pull transport builds a migration, or answers a count. */
    @Test
    fun `with no pull transport there is no migration and finishRekeyPass answers null`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = CountingUploader()
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(),
            uploader = uploader,
            probe = ScriptedProbe(true),
            recordKeys = keys,
        )

        assertNull("sync: rekeyPass: no migration, so null", service.finishRekeyPass())
        assertEquals("sync: rekeyPass: nothing re-sealed", emptyList<ResealCall>(), keys.resealCalls)
        assertEquals("sync: rekeyPass: nothing uploaded", emptyList<SyncPush>(), uploader.pushes)
    }

    /** A failure here means a rekey pass moves the ordinary walk's state: pending, the cursor or the walk problem. */
    @Test
    fun `a rekey pass leaves the next ordinary pass walking from the top`() {
        val rig = MigrationRig()
        rig.fake.version = 2
        rig.items = listOf(
            migrationLive(clientId(1), 1, 1, "frame-old"),
            migrationLive(clientId(2), 2, 1, "frame-old"),
        )
        rig.uploader.script(UploadOutcome.UNREACHABLE)
        rig.drain()
        assertEquals("sync: rekeyPass: the first drain stopped at the first record", 1, rig.uploader.pushes.size)

        val counts = rig.service.finishRekeyPass()

        assertEquals("sync: rekeyPass: both converted by the pass", RekeyPassCounts(2, 0), counts)
        assertEquals("sync: rekeyPass: both replaced, the counts moved by the pass", 2, rig.counts().replaced)
        assertEquals("sync: rekeyPass: no failure counted", 0, rig.counts().failed)

        rig.drain()
        assertEquals(
            "sync: rekeyPass: the ordinary pass walks from the top, both records",
            listOf(clientId(1), clientId(2)),
            rig.resealedIds().takeLast(2),
        )
        assertEquals("sync: rekeyPass: five re-seal calls in all", 5, rig.resealedIds().size)
    }
}
