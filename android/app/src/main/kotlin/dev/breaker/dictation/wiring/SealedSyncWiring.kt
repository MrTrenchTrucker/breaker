package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.sync.AccountReseal
import dev.breaker.dictation.sync.PendingSealedTransport
import dev.breaker.dictation.sync.QueuedSyncService
import dev.breaker.dictation.sync.RekeyPassCounts
import dev.breaker.dictation.sync.SyncUploader
import dev.breaker.dictation.sync.convertWaitingCopies
import java.security.MessageDigest

/**
 * The two parts the sync queue needs for sealed rows (ADR-006, ADR-018, issue #19): the record keys
 * port and the pending-sealed fetch. Both are null when sync is off; then the queue is never started
 * and no take of the phone is pushed. The app hands [keys] to the queue and to the older-rows read.
 * A password change and the rekey finish build parts of their own, with sync on or off: see
 * [convertWaitingCopiesWith] and [resealPass].
 */
internal class SealedSync(val keys: RecordKeys?, val pending: PendingSealedTransport?)

/**
 * The record keys port: the crypto module's [RecordKeysImpl] over the app's own credential vault,
 * the file the phone login and the website sign-in store the account keys in. It reads the keys
 * afresh on every call and keeps none, so one per process is enough. With it every push is sealed
 * at the stored key version, and a phone with no keys sends nothing rather than a plain body.
 */
internal fun recordKeysPort(credentials: CredentialVault): RecordKeys =
    RecordKeysImpl(accountKeyService(), credentials)

/**
 * Builds [SealedSync]: both parts when [syncOn], else both null and [credentials] is never asked.
 * The pending fetch is built by [pendingSealedTransport] over [serverUrl] and [addressedSession]; it tells
 * [onRefused] the session of a call answered with 401.
 */
internal fun sealedSyncParts(
    syncOn: Boolean,
    credentials: () -> CredentialVault,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
    transport: HttpTransport? = null,
    onRefused: (AddressedSession) -> Unit = {},
): SealedSync =
    if (!syncOn) SealedSync(null, null)
    else SealedSync(recordKeysPort(credentials()), pendingSealedTransport(true, serverUrl, addressedSession, transport, onRefused))

/**
 * The root's sealed sync parts: the record keys port over the root's credential vault and the pending
 * fetch over its address and [addressedSession], which is the root's own unless the caller gives the session
 * of a sync run; both null unless [syncOn]. It lives here, not in the root, so the root file stays within its
 * line cap.
 */
internal fun BreakerCompositionRoot.sealedSync(
    syncOn: Boolean,
    onRefused: (AddressedSession) -> Unit = {},
    addressedSession: () -> AddressedSession? = this.addressedSession,
): SealedSync =
    sealedSyncParts(syncOn, { credentialVault }, serverUrl, addressedSession, onRefused = onRefused)

/**
 * Runs [convert] over the parts built with sync on, whatever the build: a release build with sync off
 * also has to save the waiting agent results before a password change, because the change deletes
 * them. Only those results are sent, no take of the phone. The answer is that of [convert]: null
 * stops the change, a number says how many results can never be saved. Missing parts answer null too.
 *
 * [convert] gets an uploader of its own, because the one of the queue service sends only inside a sync run
 * and this step is none: it holds the auth lock, and a run needs the drain lock. The fetch and the uploader
 * keep to the session the step begins with. When a website return stores another session, nothing more is
 * sent and the change stops, so no result of one person reaches the account of another.
 */
internal fun convertWaitingCopiesWith(
    credentials: () -> CredentialVault,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
    transport: HttpTransport? = null,
    convert: (PendingSealedTransport, RecordKeys, SyncUploader) -> Int?,
): Int? {
    val first = addressedSession()
    val held: () -> AddressedSession? = {
        val stored = addressedSession()
        if (first != null && stored != null && stored.isSameAs(first)) stored else null
    }
    val parts = sealedSyncParts(true, credentials, serverUrl, held, transport)
    val pending = parts.pending ?: return null
    val keys = parts.keys ?: return null
    // The limits are explained in SyncHttpUploader.
    val limits = CallLimits(10_000, 30_000, 1_048_576L)
    return convert(pending, keys, SyncHttpUploader(transport ?: JdkHttpTransport(serverUrl), limits, held))
}

/**
 * The waiting step of the root: [sync] saves each waiting agent result as a history row, through the
 * record keys port, the pending fetch and the uploader of [convertWaitingCopiesWith].
 */
internal fun BreakerCompositionRoot.convertWaitingCopies(sync: QueuedSyncService): Int? =
    convertWaitingCopiesWith({ credentialVault }, serverUrl, addressedSession) { pending, keys, uploader ->
        sync.convertWaitingCopies(pending, keys, uploader)
    }

/**
 * The pass of one rekey finish, for sync on and off alike: an [AccountReseal] over one addressed session,
 * read once here, so every request of the finish carries that same address and token, also when another
 * person signs in meanwhile. Its keys port answers only the key set stored at this moment, so no row is
 * sealed with keys that arrive while the finish runs. The session is read again after the keys, and a
 * different token or address means the two do not belong together. Null when there is no session, no readable key
 * set or a changed session: nothing is sent. [isQueued] names the rows the queue holds; they are left alone.
 */
internal fun resealPass(
    addressedSession: () -> AddressedSession?,
    credentials: CredentialVault,
    serverUrl: () -> String,
    transport: HttpTransport?,
    isQueued: (String) -> Boolean,
): (() -> RekeyPassCounts?)? {
    val session = addressedSession() ?: return null
    val sameKeys = SameKeysVault.of(credentials) ?: return null
    if (addressedSession()?.isSameAs(session) != true) return null
    val oneSession: () -> AddressedSession? = { session }
    val uploader = SyncHttpUploader(
        transport = transport ?: JdkHttpTransport(serverUrl),
        limits = CallLimits(10_000, 30_000, 1_048_576L),
        addressedSession = oneSession,
    )
    val reseal = AccountReseal(pullTransport(serverUrl, oneSession, transport), uploader, recordKeysPort(sameKeys), isQueued)
    return { reseal.pass() }
}

/** [resealPass] over the root's session, credential vault and server address. */
internal fun resealPass(
    root: BreakerCompositionRoot,
    transport: HttpTransport? = null,
    isQueued: (String) -> Boolean,
): (() -> RekeyPassCounts?)? =
    resealPass(root.addressedSession, root.credentialVault, root.serverUrl, transport, isQueued)

/**
 * A read-only view of the stored keys that answers only the key set it is made from: the same key
 * version and the same data key. It keeps a digest of the data key, never the key itself.
 */
internal class SameKeysVault private constructor(
    private val inner: CredentialVault,
    private val version: Int,
    private val mark: ByteArray,
) : CredentialVault {

    override fun readKeys(): StoredAccountKeys? {
        val stored = inner.readKeys() ?: return null
        if (stored.keyVersion == version && MessageDigest.isEqual(markOf(stored), mark)) return stored
        stored.wipe()
        return null
    }

    override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: PreviousKeySlot): Unit =
        throw UnsupportedOperationException("a re-seal pass stores no keys")

    override fun wipeAll(): Unit = throw UnsupportedOperationException("a re-seal pass wipes no keys")

    companion object {
        /** The view of the keys that [inner] holds, or null when it holds none. */
        fun of(inner: CredentialVault): SameKeysVault? {
            val stored = inner.readKeys() ?: return null
            return try {
                SameKeysVault(inner, stored.keyVersion, markOf(stored))
            } finally {
                stored.wipe()
            }
        }

        private fun markOf(stored: StoredAccountKeys): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(stored.keys.dek.bytes)
    }
}
