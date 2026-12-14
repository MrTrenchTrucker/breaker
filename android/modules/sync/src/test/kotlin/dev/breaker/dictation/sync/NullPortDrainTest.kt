package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A queue that cannot be sealed sends nothing.
 *
 * The port-has-no-keys case (`stopBecausePortHasNoKeys`, RecordKeyPush.kt) already stopped the drain
 * and left the rows queued. The hole was the no-port case: with no `RecordKeys` port at all the queue
 * answered "there is no way to seal this row" by sending the text unencrypted at key version 0. That
 * is the same situation one step earlier, so it now takes the same stop - `PushRow.send` returns the
 * no-keys stop instead of building a plain push, and the rows wait for a port.
 *
 * Written against the unfixed code and watched RED: on that tree the first drain uploads the row in
 * plain, removes it from the queue and reports one pushed.
 *
 * Delete rows are not covered here on purpose. A delete row carries no body, and the module rules
 * that a delete never consults the key port (QueuedSyncService.kt), so it leaks nothing either way;
 * the last test pins that rule so this change cannot quietly widen it.
 */
class NullPortDrainTest {

    /** A failure here means a queue that cannot be sealed sends something. */
    @Test
    fun `a drain with no port sends nothing and leaves the row queued`() {
        val rig = ServiceRig(sealed = false)
        rig.queue(clientId(1))

        val report = rig.push()

        assertEquals("android_sync: nothing is pushed, one row is counted", SyncReport(0, 1, 0), report)
        assertTrue(
            "android_sync: the uploader is never called, got ${rig.uploader.received}",
            rig.uploader.received.isEmpty(),
        )
        assertEquals("android_sync: the row stays queued", 1, rig.database.count())
        assertEquals(
            "android_sync: the queued row keeps its text",
            "quartz marmalade for " + clientId(1),
            rig.database.head()?.text,
        )
    }

    /** A failure here means the no-port case still reaches the plain push, by another route. */
    @Test
    fun `the push row stops with the no-keys stop instead of building a plain push`() {
        val rig = ServiceRig(sealed = false)
        rig.queue(clientId(1))

        val result = PushRow(rig.database, rig.uploader, null).send(rig.database.head()!!)

        assertTrue("android_sync: the push row stops with NoKeys, got $result", result is PushRowResult.NoKeys)
        assertTrue("android_sync: the uploader is never called", rig.uploader.received.isEmpty())
        assertEquals("android_sync: the row was not removed", 1, rig.database.count())
    }

    /** A failure here means the two no-keys cases stopped being the same thing. */
    @Test
    fun `a port that reports no keys gives the same stop as no port at all`() {
        val rig = PortRig()
        rig.keys.version = 0
        rig.queue(clientId(1))

        val report = rig.push()

        assertEquals("android_sync: nothing is pushed, one row is counted", SyncReport(0, 1, 0), report)
        assertTrue("android_sync: the uploader is never called", rig.uploader.received.isEmpty())
        assertEquals("android_sync: the row stays queued", 1, rig.database.count())
    }

    /** A failure here means a stopped row is lost, or a port cannot pick it up later. */
    @Test
    fun `a stopped row is sent sealed as soon as a port reports keys`() {
        val rig = PortRig()
        rig.keys.version = 0
        rig.queue(clientId(1))

        assertEquals("android_sync: the first drain stops", SyncReport(0, 1, 0), rig.push())
        rig.keys.version = 1
        val report = rig.push()

        assertEquals("android_sync: the row is pushed once the port holds keys", SyncReport(1, 0, 0), report)
        val push = rig.uploader.received.single()
        assertEquals("android_sync: the push carries the port's key version", 1, push.keyVersion)
        assertEquals("android_sync: the port sealed the body", rig.keys.frameFor(clientId(1), 1), push.encrypted)
        assertEquals("android_sync: the queue is empty", 0, rig.database.count())
    }

    /** A failure here means a delete row no longer goes out, or went out as a plain save. */
    @Test
    fun `a queued delete still goes out with no port`() {
        val rig = ServiceRig(sealed = false)
        rig.service.enqueueDelete(clientId(1))

        val report = rig.push()

        assertEquals("android_sync: the delete is sent once", SyncReport(1, 0, 0), report)
        assertEquals("android_sync: the uploader is asked to delete", listOf(clientId(1)), rig.uploader.deleted)
        assertEquals("android_sync: nothing was pushed as a save", 0, rig.uploader.received.size)
    }

    /** A failure here means a stopped drain consumes the resave mark, so the re-save is never flagged. */
    @Test
    fun `a drain that sends nothing does not consume the resave mark`() {
        val rig = ServiceRig(sealed = false)
        rig.service.enqueue(aTranscription(clientId(1)), true)

        val report = rig.push()

        assertEquals("android_sync: nothing is pushed, one row is counted", SyncReport(0, 1, 0), report)
        assertTrue("android_sync: the uploader is never called", rig.uploader.received.isEmpty())
        assertTrue("android_sync: the resave mark survives a stopped drain", rig.database.takeResave(clientId(1)))
    }
}