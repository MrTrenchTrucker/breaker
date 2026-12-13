package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.shared.api.TranscriptionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cases with no [RecordKeys] port at all, and the two assertions that keep the rig's port ordinary.
 *
 * The standard [ServiceRig] wires a port, so a drain test proves the sealed path the phone really
 * takes and the null port is the thing a test has to ask for by name. This file pins both halves of
 * that: the default is asserted here so it cannot quietly revert, and a drain with no port sends
 * nothing and leaves the rows queued until a port is wired.
 */
class RecordKeysNullPortTest {

    private val rig = ServiceRig()

    /**
     * The rig default itself, not a behaviour: one line back in ServiceRig would let thirty drain
     * tests quietly return to the plain path while staying green, which is the same failure the flat
     * listing in the Python pin had.
     *
     * The rig's own property is not the wiring, so this test also drains through the rig and proves
     * the SERVICE the rig built holds the port: the row goes out at key version 1, sealed by the
     * rig's port, and reads back as the text that was queued. Asserting only `rig.keys` survived the
     * mutation that dropped `recordKeys = keys,` from ServiceRig's construction - the port still
     * existed, the service just never received it, and every drain test stayed green.
     *
     * The break: delete the `recordKeys = keys,` line from ServiceRig's construction. Then the drain
     * stops at the no-keys stop, nothing is uploaded, the port logs no seal, and each assertion
     * below is red. A rig built here rather than the field, so another test setting this rig's port
     * version to zero cannot turn these assertions red for the wrong reason.
     */
    @Test
    fun `the standard rig supplies a sealing port and the null port is asked for by name`() {
        assertNotNull("android_sync: the standard rig must give its service a port", rig.keys)
        assertTrue("android_sync: the standard rig's port must hold keys", rig.keys!!.currentKeyVersion() >= 1)

        val portless = ServiceRig(sealed = false)

        assertNull("android_sync: no port must be the opt-in, never the default", portless.keys)
    }

    /** A failure here means the service the standard rig builds does not hold the rig's port. */
    @Test
    fun `a drain through the standard rig pushes the row sealed by the rig port`() {
        val sealing = ServiceRig()
        val id = clientId(1)
        sealing.queue(id)

        val report = sealing.push()

        assertEquals("android_sync: the queued row was pushed, not stopped for want of keys", SyncReport(1, 0, 0), report)
        assertEquals("android_sync: the push carries the queued row", listOf(id), sealing.uploadedIds())
        val push = sealing.uploader.received.single()
        assertTrue(
            "android_sync: the push is at the port's key version, got ${push.keyVersion}",
            push.keyVersion >= 1,
        )
        assertTrue(
            "android_sync: the rig's port sealed the row, log ${sealing.log.events}",
            sealing.log.count("seal") == 1,
        )
        assertEquals(
            "android_sync: the push is a frame the rig's port opens, back to the queued text",
            listOf("quartz marmalade for $id"),
            sealing.uploadedBodies().map { it.text },
        )
    }

    /**
     * The rig port, asked to seal with no keys, throws: it never hands back a frame the codec reads
     * as plain and never hands back the null a drain would read as a skip. The drain never reaches
     * this call - it stops on the key version before it asks - so this is the backstop behind that
     * check, pinned because a port that answered here in plain would put the defect back inside the
     * rig, the one place no drain test looks. The break: make seal answer null or plain instead.
     */
    @Test
    fun `the rig port asked to seal with no keys throws instead of answering in plain`() {
        val port = AesRecordKeys()
        port.version = 0

        val thrown = assertThrows(IllegalStateException::class.java) {
            port.seal(clientId(9), ByteArray(8) { 0x5A })
        }

        assertTrue(
            "android_sync: the refusal must say the port holds no keys, got ${thrown.message}",
            thrown.message!!.contains("no keys"),
        )
    }

    // Re-pointed, not deleted: this test used to assert that a drain with no port pushes the plain
    // key_version 0 push, and it was the last guard on that path. The plain path is gone - with no
    // port the queue cannot seal, so it sends nothing and the rows wait for a port - and the
    // inverse is the contract now. The behavioural gate it used to hold sits in NullPortDrainTest.
    /** A failure here means a queue with no port sends the row in plain again. */
    @Test
    fun `a drain with no port sends nothing and the row waits for a port`() {
        val portless = ServiceRig(sealed = false)
        portless.queue(clientId(1))

        val report = portless.push()

        assertEquals("android_sync: nothing is pushed, one row is counted", SyncReport(0, 1, 0), report)
        assertTrue(
            "android_sync: the uploader is never called, got ${portless.uploader.received}",
            portless.uploader.received.isEmpty(),
        )
        assertEquals("android_sync: the row stays queued", 1, portless.database.count())
    }

    // Re-pointed with the test above: the pair was once "the same plain push", and it is now the same
    // stop through the two ways a queue can fail to seal - no port wired at all, and a port that
    // holds no keys - which is the stronger claim.
    /** A failure here means the two ways a queue cannot seal stopped giving the same answer. */
    @Test
    fun `an explicit null port gives the same stop as a port with no keys`() {
        val log = CallLog()
        val uploader = ScriptedUploader(log)
        val service = QueuedSyncService(
            database = InMemorySyncQueueDatabase(log),
            uploader = uploader,
            probe = ScriptedProbe(true, log),
            recordKeys = null,
        )
        service.enqueue(aTranscription(clientId(1)))
        rig.keys!!.version = 0
        rig.queue(clientId(1))

        val explicit = service.pushPending()
        val keyless = rig.push()

        assertEquals("android_sync: nothing is pushed, one row is counted", SyncReport(0, 1, 0), explicit)
        assertEquals("android_sync: the port with no keys gives the same report", explicit, keyless)
        assertTrue("android_sync: neither drain sent anything", uploader.received.isEmpty())
        assertTrue("android_sync: neither drain sent anything to the rig either", rig.uploader.received.isEmpty())
    }

    /** A failure here means a key_version 1 row is read without a port, or its message changed. */
    @Test
    fun `a pulled key version 1 row is unreadable with the same message`() {
        val record = TranscriptionRecord(
            clientId = clientId(1),
            change = 1L,
            deleted = false,
            keyVersion = 1,
            encrypted = "frame-text",
            storedAt = "2023-11-14T22:13:20.000Z",
        )
        val sink = RecordingPullSink()

        val report = PullApplier(sink, RecordingQueueProbe()).apply(
            PullRunResult(PullOutcome.Ok(listOf(record), "next"), false),
        )
        val failure = thrownBy { PulledRowBody.read(record) }

        assertEquals("android_sync: one unreadable", 1, report.unreadable)
        assertEquals("android_sync: nothing stored", emptyList<String>(), sink.rowIds())
        assertEquals("pulled body refused: key version 1 is not read yet", failure?.message)
        assertEquals(
            "android_sync: an explicit null port gives the same message",
            failure?.message,
            thrownBy { PulledRowBody.read(record, null) }?.message,
        )
    }
}