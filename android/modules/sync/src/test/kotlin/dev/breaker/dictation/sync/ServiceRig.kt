package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.shared.api.sync.SyncBody
import dev.breaker.shared.api.sync.SyncBodyCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * One [QueuedSyncService] wired to a fresh set of test doubles that share one [CallLog].
 *
 * The probe says reachable unless the test says otherwise. The doubles are public properties, so a
 * test scripts them before it calls the service and reads them afterwards.
 *
 * The service is wired with a [AesRecordKeys] port unless the test asks for no port by name
 * (`sealed = false`), because the phone always wires the port when sync is on and a drain test should
 * prove the sealed path the phone really takes. A test about the null port takes `sealed = false`
 * and says so in its name; the default is asserted by `RecordKeysNullPortTest`.
 */
internal class ServiceRig(reachable: Boolean = true, sealed: Boolean = true) {

    val log = CallLog()
    val database = InMemorySyncQueueDatabase(log)
    val uploader = ScriptedUploader(log)
    val probe = ScriptedProbe(reachable, log)

    /** The port the service seals with, or null when this rig was built with `sealed = false`. */
    val keys: AesRecordKeys? = if (sealed) AesRecordKeys(log) else null

    val service = QueuedSyncService(
        database = database,
        uploader = uploader,
        probe = probe,
        recordKeys = keys,
    )

    /** Enqueues one transcription per id, in the order given, with the default distinctive text. */
    fun queue(vararg ids: String) {
        ids.forEach { service.enqueue(aTranscription(it)) }
    }

    /** One drain. */
    fun push(): SyncReport = service.pushPending()

    /** The client ids the uploader received, in the order received. */
    fun uploadedIds(): List<String> = uploader.received.map { it.clientId }

    /**
     * The bodies the uploader received, in the order received. With a port (this rig's default) each
     * push is opened through it, so a row that went out sealed reads back as the body it carried; with
     * `sealed = false` each push is the plain padded base64 the codec decodes directly.
     */
    fun uploadedBodies(): List<SyncBody> = uploader.received.map { push ->
        if (keys == null) {
            SyncBodyCodec.decodePlain(push.encrypted)
        } else {
            val body = keys.open(push.clientId, push.keyVersion, push.encrypted)
                ?: throw AssertionError(
                    "android_sync: the push of ${push.clientId} is not a frame this rig's port can open",
                )
            SyncBodyCodec.decodeBody(body)
        }
    }

    /** Fails unless nothing was uploaded or removed since the rig was built. */
    fun assertNothingUploadedOrRemoved(context: String) {
        assertTrue("android_sync: $context: the uploader must not be called, got ${uploadedIds()}", uploader.received.isEmpty())
        assertEquals("android_sync: $context: nothing may be removed from the queue", 0, database.removeCalls)
    }
}
