package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.sync.PendingSealedTransport

/**
 * The two parts the sync queue needs for sealed rows (ADR-006, ADR-018, issue #19): the record keys
 * port and the pending-sealed fetch. Both are null when sync is off; then the queue is never started
 * and nothing is pushed at all. The app hands [keys] to the queue and to the older-rows read.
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
 * The pending fetch is built by [pendingSealedTransport] over [serverUrl] and [addressedSession].
 */
internal fun sealedSyncParts(
    syncOn: Boolean,
    credentials: () -> CredentialVault,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
    transport: HttpTransport? = null,
): SealedSync =
    if (!syncOn) SealedSync(null, null)
    else SealedSync(recordKeysPort(credentials()), pendingSealedTransport(true, serverUrl, addressedSession, transport))

/**
 * The root's sealed sync parts: the record keys port over the root's credential vault and the pending
 * fetch over its address and session; both null unless [syncOn]. It lives here, not in the root, so the
 * root file stays within its line cap.
 */
internal fun BreakerCompositionRoot.sealedSync(syncOn: Boolean): SealedSync =
    sealedSyncParts(syncOn, { credentialVault }, serverUrl, addressedSession)
