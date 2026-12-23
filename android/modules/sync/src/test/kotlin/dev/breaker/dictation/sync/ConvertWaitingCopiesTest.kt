package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.port.RecordKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The conversion of every waiting copy right before a password change: a number means the change may
 * go ahead and says how many copies can never be saved, null means a fault that can pass stops it.
 */
class ConvertWaitingCopiesTest {

    /**
     * A port that cannot convert the ids in [refused] and answers [convertible] when asked whether
     * such a box can be converted. [asked] keeps a copy of each box it is asked about.
     */
    private class RefusingKeys(
        private val inner: FakeRecordKeys,
        private val refused: Set<String>,
        private val convertible: () -> Boolean? = { false },
    ) : RecordKeys by inner {
        val asked = ArrayList<List<Byte>>()

        override fun convertSealed(clientId: String, sealedBox: ByteArray): SealedRecord? {
            val answer = inner.convertSealed(clientId, sealedBox)
            return if (clientId in refused) null else answer
        }

        override fun sealedConvertible(sealedBox: ByteArray): Boolean? {
            asked.add(sealedBox.toList())
            return convertible()
        }
    }

    private fun rig(vararg ids: Int): PendingRig {
        val rig = PendingRig()
        rig.fake.version = 2
        rig.ids = ids.toList()
        return rig
    }

    private fun PendingRig.convert(keys: RecordKeys = fake): Int? = service.convertWaitingCopies(pending, keys, uploader)

    /** Makes the server answer exactly [entries], in order. */
    private fun PendingRig.serve(vararg entries: String) {
        val body = pendingList(entries.toList())
        answerOverride = { PullTransportResult.Answered(200, body) }
    }

    private fun row(n: Int): String = pendingRow(clientId(n), boxText(n))

    private fun ids(vararg n: Int): List<String> = n.map { clientId(it) }

    private fun refusal(status: Int) = PermanentRefusalException(status, "refused")

    @Test
    fun `every row of a long list is converted and uploaded in the same call`() {
        val rig = rig()
        rig.ids = (1..60).toList()

        assertEquals("android_sync: nothing is lost", 0, rig.convert())
        assertEquals("android_sync: every row is uploaded", (1..60).map { clientId(it) }, rig.uploadedIds())
        assertEquals("android_sync: a single list request", 1, rig.pending.calls)
    }

    @Test
    fun `an empty list answers zero and uploads nothing`() {
        val rig = rig()

        assertEquals("android_sync: nothing is lost", 0, rig.convert())
        assertEquals("android_sync: a single list request", 1, rig.pending.calls)
        assertEquals("android_sync: nothing uploaded", emptyList<String>(), rig.uploadedIds())
    }

    @Test
    fun `a list that cannot be read answers null and uploads nothing`() {
        val good = pendingList(listOf(row(1)))
        val answers = listOf<() -> PullTransportResult>(
            { PullTransportResult.Answered(401, good) },
            { PullTransportResult.Answered(403, good) },
            { PullTransportResult.Answered(409, good) },
            { PullTransportResult.Answered(429, good) },
            { PullTransportResult.Answered(503, good) },
            { PullTransportResult.Unreachable },
            { throw IllegalStateException("android_sync: transport broke") },
            { PullTransportResult.Answered(200, "{\"items\":[]}") },
            { PullTransportResult.Answered(200, "not json") },
        )
        for (answer in answers) {
            val rig = rig()
            rig.answerOverride = answer

            assertNull("android_sync: the change must stop", rig.convert())
            assertEquals("android_sync: nothing uploaded", emptyList<String>(), rig.uploadedIds())
        }
    }

    @Test
    fun `malformed entries of a good list are counted and the others are saved`() {
        val alone = rig()
        alone.serve("5", pendingRow(clientId(2), "@@"))
        assertEquals("android_sync: both entries are lost", 2, alone.convert())
        assertEquals("android_sync: nothing uploaded", emptyList<String>(), alone.uploadedIds())

        val mixed = rig()
        mixed.serve(row(1), "5", row(3))
        assertEquals("android_sync: one entry is lost", 1, mixed.convert())
        assertEquals("android_sync: the good ones are uploaded", ids(1, 3), mixed.uploadedIds())
    }

    @Test
    fun `a malformed entry whose id waits in the queue is not counted`() {
        val rig = rig()
        rig.service.enqueue(aTranscription(clientId(2)))
        rig.serve(row(1), pendingRow(clientId(2), "@@"))

        assertEquals("android_sync: the phone holds that take", 0, rig.convert())
    }

    @Test
    fun `a copy the port says can never be converted is counted`() {
        val alone = rig(2)
        assertEquals("android_sync: one copy is lost", 1, alone.convert(RefusingKeys(alone.fake, setOf(clientId(2)))))
        assertEquals("android_sync: nothing uploaded", emptyList<String>(), alone.uploadedIds())

        val mixed = rig(1, 2, 3)
        val keys = RefusingKeys(mixed.fake, setOf(clientId(2)))
        assertEquals("android_sync: one copy is lost", 1, mixed.convert(keys))
        assertEquals("android_sync: the good ones are uploaded", ids(1, 3), mixed.uploadedIds())
        assertEquals("android_sync: asked with the box before the wipe", listOf(boxBytes(2).toList()), keys.asked)
    }

    @Test
    fun `an upload refused for good is counted and the others are saved`() {
        for (status in listOf(400, 413)) {
            val alone = rig(1)
            alone.uploader.thenThrow(refusal(status))
            assertEquals("android_sync: one copy is lost", 1, alone.convert())

            val mixed = rig(1, 2, 3)
            mixed.uploader.script(UploadOutcome.CONFIRMED)
            mixed.uploader.thenThrow(refusal(status))
            assertEquals("android_sync: one copy is lost", 1, mixed.convert())
            assertEquals("android_sync: the later row is tried", ids(1, 2, 3), mixed.uploadedIds())
        }
    }

    @Test
    fun `every counted kind adds to one number`() {
        val rig = rig()
        rig.serve(row(1), row(2), row(3), row(4), "5", row(6))
        rig.uploader.script(UploadOutcome.CONFIRMED)
        rig.uploader.thenThrow(refusal(400))
        rig.uploader.thenThrow(refusal(413))

        assertEquals("android_sync: four are lost", 4, rig.convert(RefusingKeys(rig.fake, setOf(clientId(2)))))
        assertEquals("android_sync: uploads", ids(1, 3, 4, 6), rig.uploadedIds())
    }

    @Test
    fun `the count covers a long list`() {
        val rig = rig()
        rig.ids = (1..120).toList()
        val lost = (3..120 step 3).map { clientId(it) }.toSet()

        assertEquals("android_sync: every third copy is lost", 40, rig.convert(RefusingKeys(rig.fake, lost)))
        assertEquals("android_sync: the rest is uploaded", 80, rig.uploadedIds().size)
    }

    @Test
    fun `a copy the port calls convertible but does not convert stops at that row`() {
        val rig = rig(1, 2, 3)

        assertNull("android_sync: the change must stop", rig.convert(RefusingKeys(rig.fake, setOf(clientId(2))) { true }))
        assertEquals("android_sync: the later row is not uploaded", ids(1), rig.uploadedIds())
        assertEquals("android_sync: the later row is not converted", ids(1, 2), rig.convertedIds())
    }

    @Test
    fun `a copy the port cannot tell about stops at that row`() {
        val answers = listOf<() -> Boolean?>(
            { null },
            { throw IllegalStateException("android_sync: crypto broke") },
        )
        for (answer in answers) {
            val rig = rig(1, 2, 3)

            assertNull("android_sync: the change must stop", rig.convert(RefusingKeys(rig.fake, setOf(clientId(2)), answer)))
            assertEquals("android_sync: the later row is not uploaded", ids(1), rig.uploadedIds())
        }
    }

    @Test
    fun `an upload fault that can pass answers null at the failing row`() {
        val failures = listOf<(CountingUploader) -> Unit>(
            { it.thenThrow(refusal(401)) },
            { it.thenThrow(refusal(403)) },
            { it.thenThrow(refusal(409)) },
            { it.thenThrow(PermanentRefusalException(429, "rate limited", retryAfterSeconds = 7)) },
            { it.thenThrow(refusal(503)) },
            { it.thenThrow(IllegalStateException("android_sync: uploader broke")) },
            { it.script(UploadOutcome.FAILED) },
            { it.script(UploadOutcome.UNREACHABLE) },
        )
        for (failure in failures) {
            val rig = rig(1, 2)
            failure(rig.uploader)

            assertNull("android_sync: the change must stop", rig.convert())
            assertEquals("android_sync: no later upload", ids(1), rig.uploadedIds())
        }
    }

    @Test
    fun `losses counted before a fault do not let the change go on`() {
        val rig = rig()
        rig.serve("5", row(1), row(2))
        rig.uploader.thenThrow(refusal(400))
        rig.uploader.script(UploadOutcome.FAILED)

        assertNull("android_sync: the change must stop", rig.convert())
    }

    @Test
    fun `a queued id is not uploaded and counts as held`() {
        val rig = rig(1, 2, 3)
        rig.service.enqueue(aTranscription(clientId(2)))

        assertEquals("android_sync: nothing is lost", 0, rig.convert())
        assertEquals("android_sync: only the others are uploaded", ids(1, 3), rig.uploadedIds())
    }

    @Test
    fun `a row remembered as bad by an earlier pass is tried again`() {
        val rig = rig(1)
        rig.uploader.thenThrow(refusal(400))
        val conversion = PendingConversion(rig.pending, rig.database, rig.uploader, rig.fake)
        conversion.pass()

        assertEquals("android_sync: nothing is lost", 0, conversion.convertAll())
        assertEquals("android_sync: the row is uploaded again", ids(1, 1), rig.uploadedIds())
    }

    @Test
    fun `a port with no keys answers null and asks for no list`() {
        val rig = rig(1)
        rig.fake.version = 0

        assertNull("android_sync: the change must stop", rig.convert())
        assertEquals("android_sync: no list request", 0, rig.pending.calls)
    }

    @Test
    fun `it answers while a drain is running`() {
        val rig = PortRig()
        rig.keys.version = 2
        rig.queue(clientId(9))
        val body = pendingList(listOf(row(1)))
        val pending = ScriptedPending { PullTransportResult.Answered(200, body) }
        var inside: Int? = null
        rig.uploader.onUpload = { sent ->
            if (sent.clientId == clientId(9)) inside = rig.service.convertWaitingCopies(pending, rig.keys, rig.uploader)
        }

        rig.push()

        assertEquals("android_sync: converted inside the drain", 0, inside)
        assertEquals("android_sync: the queued row, then the copy", ids(9, 1), rig.uploader.received.map { it.clientId })
    }

    @Test
    fun `a service built with no port and no pending transport converts`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = CountingUploader()
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(),
            uploader = uploader,
            probe = ScriptedProbe(true),
        )
        val body = pendingList(listOf(row(1)))
        val pending = ScriptedPending { PullTransportResult.Answered(200, body) }

        assertEquals("android_sync: nothing is lost", 0, service.convertWaitingCopies(pending, keys, uploader))
        assertEquals("android_sync: the copy is uploaded", ids(1), uploader.pushes.map { it.clientId })
    }

    /** A failure here means the copies wait for a sync run, so no password change goes through while one waits. */
    @Test
    fun `the copies go to the given uploader, outside any run`() {
        val keys = FakeRecordKeys().apply { version = 2 }
        val own = CountingUploader()
        val given = CountingUploader()
        var runs = 0
        val scope = object : SyncRunScope {
            override fun begin() {
                runs++
            }

            override fun end() {
                runs++
            }
        }
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(),
            uploader = own,
            probe = ScriptedProbe(true),
            runScope = scope,
        )
        val body = pendingList(listOf(pendingRow(clientId(1), boxText(1))))
        val pending = ScriptedPending { PullTransportResult.Answered(200, body) }

        assertEquals("android_sync: nothing is lost", 0, service.convertWaitingCopies(pending, keys, given))
        assertEquals("android_sync: the given uploader gets the copy", ids(1), given.pushes.map { it.clientId })
        assertEquals("android_sync: the uploader of the drain gets nothing", 0, own.pushes.size)
        assertEquals("android_sync: no run is opened or ended", 0, runs)
    }
}
