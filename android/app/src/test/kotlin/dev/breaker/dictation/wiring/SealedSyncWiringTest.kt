package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.OlderBound
import dev.breaker.dictation.core.port.OlderResult
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.core.port.SyncService
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.sync.UploadOutcome
import dev.breaker.shared.api.SyncPush
import dev.breaker.shared.api.sync.SyncBody
import dev.breaker.shared.api.sync.SyncBodyCodec
import dev.breaker.shared.api.sync.SyncSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A vault that holds one fixed key set at [version] (or nothing); every read is a fresh copy. */
private class SswVault(private val version: Int?) : CredentialVault {
    private val dek = ByteArray(32) { (it + 1).toByte() }
    private val box = ByteArray(32) { (it + 101).toByte() }

    override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: dev.breaker.dictation.core.model.PreviousKeySlot) = Unit

    override fun readKeys(): StoredAccountKeys? {
        val v = version ?: return null
        val keys = AccountKeys(DataEncryptionKey(dek.copyOf()), BoxPrivateKey(box.copyOf()))
        try {
            return StoredAccountKeys(keys, v)
        } finally {
            keys.wipe()
        }
    }

    override fun wipeAll() = Unit
}

/**
 * The app's sealed sync wiring (issue #19): the record keys port the queue and the older-rows read
 * get is the crypto module's RecordKeysImpl over the app's credential vault, only when sync is on;
 * a sealed push leaves the phone at the vault's key version with no plain body; and an older row
 * sealed at key_version 1 is opened through the same port. The vault, the HTTP transport, the sync
 * service and the worker's scheduler are fakes: no Android class and no network.
 */
class SealedSyncWiringTest {

    companion object {
        private const val BASE = "https://server.test"
        private const val CLIENT_ID = "0f9c4d1e-6a2b-4c3d-9e8f-1a2b3c4d5e6f"
    }

    private val body = SyncBody("ten four good buddy", SyncSource.LOCAL, "small.en", 1_200, 1_700_000_000_000L)

    private fun session(): AddressedSession =
        AddressedSession(BASE, AuthSession("u1", "user", "token-a", UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L))

    /** Answers every request with one canned reply and keeps the requests. No network. */
    private class FakeTransport(private val reply: BytesReply) : HttpTransport {
        val requests = mutableListOf<CallRequest>()

        override fun send(request: CallRequest): BytesReply {
            requests.add(request)
            return reply
        }

        override fun open(request: CallRequest): dev.breaker.dictation.http.StreamReply =
            throw UnsupportedOperationException("open is not used by the sync wiring")
    }

    private class NoSyncService : SyncService {
        override fun enqueue(transcription: Transcription) = Unit
        override fun enqueueDelete(clientId: String) = Unit
        override fun pushPending(): SyncReport = SyncReport(0, 0)
    }

    private class NoScheduler : SyncScheduler {
        override fun runSoon(block: () -> Unit) = Unit
        override fun runAfter(delayMs: Long, block: () -> Unit): SyncScheduler.Handle =
            object : SyncScheduler.Handle {
                override fun cancel() = Unit
            }
    }

    private class InlineBackground : Background {
        override fun submit(block: () -> Unit) = block()
    }

    private fun parts(syncOn: Boolean, vault: () -> CredentialVault): SealedSync =
        sealedSyncParts(syncOn, vault, { BASE }, { session() }, FakeTransport(BytesReply(200, ByteArray(0))))

    @Test
    fun `with sync off neither part is built and the vault is never asked`() {
        var asked = 0
        val parts = parts(false) { asked++; SswVault(1) }
        assertNull("android_app: a build where sync is not allowed must hand the queue no record keys", parts.keys)
        assertNull("android_app: a build where sync is not allowed must have no pending-sealed fetch", parts.pending)
        assertEquals("android_app: the vault must not be asked when sync is off", 0, asked)
    }

    @Test
    fun `with sync on the queue gets the record keys over the given vault and the pending fetch`() {
        val vault = SswVault(1)
        val parts = parts(true) { vault }
        assertTrue("android_app: sync on must hand the queue RecordKeysImpl", parts.keys is RecordKeysImpl)
        assertEquals("android_app: the port must read the given vault", 1, parts.keys!!.currentKeyVersion())
        assertTrue("android_app: sync on must build the pending-sealed fetch", parts.pending is PendingSealedHttpTransport)
    }

    @Test
    fun `the port is the crypto module's record keys over the given vault`() {
        val port = recordKeysPort(SswVault(1))
        assertTrue("android_app: the record keys port must be RecordKeysImpl", port is RecordKeysImpl)
        assertEquals("android_app: the port must read the key version stored with the keys", 1, port.currentKeyVersion())
    }

    @Test
    fun `a phone with no keys stored reports key version 0 and seals nothing`() {
        val port = recordKeysPort(SswVault(null))
        assertEquals("android_app: no stored keys must read as key version 0", 0, port.currentKeyVersion())
        assertNull("android_app: no stored keys must seal nothing", port.seal(CLIENT_ID, SyncBodyCodec.encodeBody(body)))
    }

    @Test
    fun `a sealed push leaves the phone at key version 1 with no plain body`() {
        val port = recordKeysPort(SswVault(1))
        val maybe: SealedRecord? = port.seal(CLIENT_ID, SyncBodyCodec.encodeBody(body))
        assertNotNull("android_app: a phone with keys must seal the body", maybe)
        val sealed = maybe!!
        assertEquals("android_app: the body must be sealed at the stored key version", 1, sealed.keyVersion)
        val transport = FakeTransport(BytesReply(204, ByteArray(0)))
        val uploader = SyncHttpUploader(transport, CallLimits(10_000, 30_000, 1_048_576L)) { session() }

        val outcome = uploader.upload(SyncPush(CLIENT_ID, sealed.keyVersion, sealed.encrypted, null))

        assertEquals(UploadOutcome.CONFIRMED, outcome)
        val sent = String(transport.requests.single().body!!, Charsets.UTF_8)
        assertTrue("android_app: the push must carry key_version 1, sent: ${sent.length} chars", sent.contains("\"key_version\":1"))
        assertFalse("android_app: the push must not carry the plain body", sent.contains(SyncBodyCodec.encodePlain(body)))
        assertFalse("android_app: the push must not carry the dictated text", sent.contains(body.text))
    }

    private fun olderPage(encrypted: String): ByteArray =
        ("{\"items\":[{\"client_id\":\"$CLIENT_ID\",\"change\":7,\"deleted\":false,\"key_version\":1," +
            "\"encrypted\":\"$encrypted\",\"stored_at\":\"2026-12-06T10:00:00.000Z\"}]," +
            "\"next\":\"1700000000000-7\",\"more\":false}").toByteArray(Charsets.UTF_8)

    private fun olderRead(keys: RecordKeys?, encrypted: String): OlderResult {
        val service = NoSyncService()
        val older = olderRowsTransport(
            syncOn = true,
            serverUrl = { BASE },
            addressedSession = { session() },
            syncService = service,
            worker = SyncWorker(service = service, background = InlineBackground(), scheduler = NoScheduler(), sessionGate = { session().session }),
            transport = FakeTransport(BytesReply(200, olderPage(encrypted))),
            recordKeys = keys,
        )!!
        return older.older(OlderBound(1_700_000_100_000L, null))
    }

    @Test
    fun `an older row sealed at key version 1 is opened through the port`() {
        val port = recordKeysPort(SswVault(1))
        val sealed = port.seal(CLIENT_ID, SyncBodyCodec.encodeBody(body))!!
        val page = olderRead(port, sealed.encrypted) as OlderResult.Page
        assertEquals("android_app: the sealed older row must be opened and shown", listOf(body.text), page.rows.map { it.text })
        assertEquals(0, page.skipped)
    }

    @Test
    fun `without the port an older sealed row is left out and counted`() {
        val port = recordKeysPort(SswVault(1))
        val sealed = port.seal(CLIENT_ID, SyncBodyCodec.encodeBody(body))!!
        val page = olderRead(null, sealed.encrypted) as OlderResult.Page
        assertTrue(page.rows.isEmpty())
        assertEquals(1, page.skipped)
    }
}
