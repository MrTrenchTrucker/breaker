package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxKeyPair
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.CryptoRefused
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.KeyEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.PreviousKeyState
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.model.WrappedBoxPrivateKey
import dev.breaker.dictation.core.model.WrappedPreviousDek
import dev.breaker.dictation.core.model.WrappedDek
import dev.breaker.shared.api.LoginResponse
import java.util.Base64

/**
 * The account key step of a password sign-in. It runs inside the one key derivation of that
 * sign-in, with the key-encryption key that derivation made, and stores the account keys through
 * the credential vault. The caller stores the session only after [settle] returns.
 *
 * When the login reply holds no keys, the flow makes a new data key and box key pair, wraps them,
 * uploads them and stores them. When the server answers that the account already has keys, the
 * flow asks for one more login with the same verifier and opens the keys that reply holds; it
 * never asks twice. When the reply holds keys, the flow opens them, checks the public key and
 * stores them. Before any of that, the record on disk is held against the reply's key version: a
 * stale record is dropped before the reply's keys are stored, and a server whose version for this
 * account went backwards refuses the login - that bound, not the record's format, is the check.
 * The keys of another, known account are no bound ([replacesKnownOther]): they are replaced.
 * The previous wrapped key, the reset time and the re-key time of a reply are not
 * read here: an unfinished re-key is a later step.
 *
 * Every key object the flow makes is wiped and every byte array it holds is zeroed on every path.
 * No failure text carries a key, a wrapped byte, a key version or a token.
 */
internal class AccountKeyFlow(
    private val ports: AccountKeyPorts,
    private val guard: AccountChangeGuard? = null,
    private val newAccountId: Long = 0L,
    private val previousOf: () -> PreviousIdentity = { PreviousIdentity.None },
) {

    /**
     * The bound: the record on disk against the key version the server answered with. It compares
     * the versions of one account: the versions of another account say nothing about this server
     * going back. A stored version **below** the server's means the file is stale: it is not
     * served, it is dropped best effort before the reply's keys are stored, and the login
     * continues. A stored version **above** the server's means the server went backwards: the
     * login is refused with [AuthFailureReason.KEY_VERSION_REGRESSED] and surfaced, nothing is
     * stored and nothing is wiped - refusing destroys nothing. The one exception is a sign-in that
     * [replacesKnownOther]: it continues. A stored session that names no account is refused,
     * because nobody can say whose keys they are; signing out clears them. The format of the
     * record is never the bound; only the version is, and a record that carries no version at all
     * is no bound either.
     */
    private fun crossCheck(serverVersion: Int) {
        val stored = try {
            ports.credentials.readKeys()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            if (stored.keyVersion < 1) return
            if (stored.keyVersion > serverVersion) {
                // Nothing is wiped here: the store this flow does next clears the other account's
                // data through the guard, drops its held key and overwrites its keys.
                if (replacesKnownOther(guard, newAccountId, previousOf)) return
                throw AuthFailure(AuthFailureReason.KEY_VERSION_REGRESSED)
            }
            // The wipe is skipped while a previous slot is held: the held key must survive the
            // jump, and the store this flow does next overwrites the stale record anyway.
            if (stored.keyVersion < serverVersion && !stored.hasPreviousDek) {
                try {
                    ports.credentials.wipeAll()
                } catch (_: Exception) {
                    // Best effort: a wipe that does not happen leaves the old record, and the
                    // store this flow does next overwrites it with the reply's keys anyway.
                }
            }
        } finally {
            stored.wipe()
        }
    }

    /**
     * Sets up or opens the account keys for the login reply [first] and returns the reply the
     * session is made from: [first], or the reply of the one more login after a conflict.
     * [upload] sends the keys request with the bearer and returns the new key version, or null when
     * the server answered 409; it throws [AuthFailure] on every other outcome. [relogin] makes one
     * more login request with the same verifier. [dropToken] asks for a best-effort logout of the
     * given token.
     */
    fun settle(
        kek: KeyEncryptionKey,
        salt: ByteArray,
        first: LoginResponse,
        upload: (bearer: String, body: ByteArray) -> Int?,
        relogin: () -> LoginResponse,
        dropToken: (String) -> Unit,
    ): SettledLogin {
        if (first.keyVersion >= 1) crossCheck(first.keyVersion)
        if (hasKeys(first)) return SettledLogin(first, unwrapAndStore(first, kek, salt))
        val version = bootstrap(kek, salt, first.token, upload)
        if (version != null) return SettledLogin(first, PreviousKeyState.COMPLETE)
        val again = relogin()
        dropToken(first.token)
        if (!hasKeys(again)) throw AuthFailure(AuthFailureReason.KEY_UPLOAD_REFUSED)
        return SettledLogin(again, unwrapAndStore(again, kek, salt))
    }

    /**
     * Finishes a held previous key. Converts through [converter] and calls [drop] only when the
     * converter reports done. Passes no guard: a finish is not a sign-in.
     */
    fun finishHeld(
        held: StoredAccountKeys,
        converter: PendingRecordConverter?,
        drop: () -> RekeyFinish = { dropHeld(held) },
    ): RekeyFinish {
        val previousKey = held.previousDek ?: return RekeyFinish.NOT_HELD
        val port = converter ?: return RekeyFinish.WAITING
        val done = try {
            port.convertPending(previousKey, held.keys)
        } catch (failure: Exception) {
            return RekeyFinish.FAILED
        }
        if (!done) return RekeyFinish.WAITING
        return drop()
    }

    /** Reads the store again and drops its held slot only when it holds what [before] holds. */
    fun dropIfUnchanged(before: StoredAccountKeys): RekeyFinish {
        val after = ports.credentials.readKeys() ?: return RekeyFinish.WAITING
        return try {
            val same = after.keyVersion == before.keyVersion &&
                after.previousKeyVersion == before.previousKeyVersion &&
                after.keys.dek.bytes.contentEquals(before.keys.dek.bytes) &&
                after.previousDek?.bytes.contentEquals(before.previousDek?.bytes)
            if (same) dropHeld(after) else RekeyFinish.WAITING
        } finally {
            after.wipe()
        }
    }

    private fun dropHeld(held: StoredAccountKeys): RekeyFinish =
        try {
            store(held.keys, held.keyVersion, PreviousKeySlot.Drop, guarded = false)
            RekeyFinish.DROPPED
        } catch (refused: AuthFailure) {
            RekeyFinish.FAILED
        }

    /**
     * The reply a session is made from, and what the previous data key did. The state is named and
     * returned rather than inferred, so the caller tells COMPLETE (the reply named no previous
     * wrap) from UNREADABLE (the reply named one that would not open) by behaviour. The file cannot
     * record the difference: the previous slot is 4 + 32 bytes with no flag, and a fresh read sees
     * only an absent slot, so UNREADABLE is learned again at every login for as long as the server
     * keeps re-sending the same unopenable wrap (ADR-006).
     */
    class SettledLogin(
        val reply: LoginResponse,
        val previousKey: PreviousKeyState,
    )

    private fun hasKeys(reply: LoginResponse): Boolean =
        reply.wrappedDek != null && reply.wrappedBoxPrivkey != null && reply.boxPubkey != null

    private fun bootstrap(
        kek: KeyEncryptionKey,
        salt: ByteArray,
        bearer: String,
        upload: (bearer: String, body: ByteArray) -> Int?,
    ): Int? {
        val dek = refusingUpload { ports.accountKeys.generateDataKey() }
        try {
            val pair = refusingUpload { ports.accountKeys.generateBoxKeyPair() }
            try {
                return wrapUploadStore(dek, pair, kek, salt, bearer, upload)
            } finally {
                pair.wipe()
            }
        } finally {
            dek.wipe()
        }
    }

    private fun wrapUploadStore(
        dek: DataEncryptionKey,
        pair: BoxKeyPair,
        kek: KeyEncryptionKey,
        salt: ByteArray,
        bearer: String,
        upload: (bearer: String, body: ByteArray) -> Int?,
    ): Int? {
        val wrappedDek = refusingUpload { ports.accountKeys.wrapDek(dek, kek, salt) }
        try {
            val wrappedBox = refusingUpload { ports.accountKeys.wrapBoxPrivateKey(pair.privateKey, dek) }
            try {
                val version = send(wrappedDek, wrappedBox, pair, bearer, upload)
                // A first upload makes the keys the phone now holds: there is no older key on this
                // phone yet, so the slot is carried over empty, which is what Keep says.
                if (version != null) store(AccountKeys(dek, pair.privateKey), version, PreviousKeySlot.Keep)
                return version
            } finally {
                wrappedBox.bytes.fill(0)
            }
        } finally {
            wrappedDek.bytes.fill(0)
        }
    }

    private fun send(
        wrappedDek: WrappedDek,
        wrappedBox: WrappedBoxPrivateKey,
        pair: BoxKeyPair,
        bearer: String,
        upload: (bearer: String, body: ByteArray) -> Int?,
    ): Int? {
        val publicBytes = pair.copyPublicKey()
        val body = try {
            refusingUpload { RequestEncoder.encodeKeys(wrappedDek.bytes, wrappedBox.bytes, publicBytes) }
        } finally {
            publicBytes.fill(0)
        }
        try {
            return upload(bearer, body)
        } finally {
            body.fill(0)
        }
    }

    private fun unwrapAndStore(reply: LoginResponse, kek: KeyEncryptionKey, salt: ByteArray): PreviousKeyState {
        val dekText = reply.wrappedDek
        val boxText = reply.wrappedBoxPrivkey
        val publicText = reply.boxPubkey
        if (dekText == null || boxText == null || publicText == null) {
            throw AuthFailure(AuthFailureReason.KEYS_UNREADABLE)
        }
        val dekBytes = decode(dekText)
        try {
            val boxBytes = decode(boxText)
            try {
                val publicBytes = decode(publicText)
                try {
                    return openAndStore(
                        dekBytes, boxBytes, publicBytes, reply.keyVersion, kek, salt, reply.prevWrappedDek,
                    )
                } finally {
                    publicBytes.fill(0)
                }
            } finally {
                boxBytes.fill(0)
            }
        } finally {
            dekBytes.fill(0)
        }
    }

    private fun openAndStore(
        dekBytes: ByteArray,
        boxBytes: ByteArray,
        publicBytes: ByteArray,
        keyVersion: Int,
        kek: KeyEncryptionKey,
        salt: ByteArray,
        previousText: String?,
    ): PreviousKeyState {
        val dek = refusing(AuthFailureReason.KEYS_UNREADABLE) {
            ports.crypto.unwrapDek(WrappedDek(dekBytes, salt), kek)
        }
        try {
            val box = refusing(AuthFailureReason.KEYS_UNREADABLE) {
                ports.accountKeys.unwrapBoxPrivateKey(WrappedBoxPrivateKey(boxBytes), dek)
            }
            try {
                verify(box, publicBytes)
                val previous = previousOf(previousText, keyVersion, dek)
                store(AccountKeys(dek, box), keyVersion, previous.slot)
                return previous.state
            } finally {
                box.wipe()
            }
        } finally {
            dek.wipe()
        }
    }

    /** What the stored record keeps of the previous data key, and what the caller is told. */
    private class PreviousKey(
        val slot: PreviousKeySlot,
        val state: PreviousKeyState,
    )

    /**
     * Reads the reply's previous wrap once, and reports both halves of it: the slot the stored
     * record keeps, and the named state the caller is given.
     *
     * No previous wrap: the re-key is complete on the server, but a held slot is kept - the drop
     * belongs to the finish flow, which writes it only after the converter reports done. A wrap
     * that opens: store it one version below the server's. A wrap that will not open - not base64,
     * the wrong size, or wrapped under another key: the slot is left exactly as it was
     * ([PreviousKeySlot.Keep]), so no drop, no rewrite and no re-seal, nothing is served from a key
     * that could not be opened, and the login still completes. The caller is told UNREADABLE, which
     * no other case produces, so the broken wrap is told apart from an absent one by behaviour and
     * not by prose.
     */
    private fun previousOf(previousText: String?, keyVersion: Int, newDek: DataEncryptionKey): PreviousKey {
        val previousBytes = try {
            previousText?.let { Base64.getDecoder().decode(it) }
        } catch (notBase64: IllegalArgumentException) {
            ByteArray(0)
        }
        if (previousBytes == null || previousBytes.isEmpty()) {
            if (previousText != null) return PreviousKey(PreviousKeySlot.Keep, PreviousKeyState.UNREADABLE)
            return PreviousKey(PreviousKeySlot.Keep, PreviousKeyState.COMPLETE)
        }
        return try {
            val opened = refusing(AuthFailureReason.KEYS_UNREADABLE) {
                ports.accountKeys.unwrapPreviousDek(WrappedPreviousDek(previousBytes), newDek, keyVersion - 1)
            }
            PreviousKey(PreviousKeySlot.Set(keyVersion - 1, opened.bytes), PreviousKeyState.STORED)
        } catch (refused: AuthFailure) {
            PreviousKey(PreviousKeySlot.Keep, PreviousKeyState.UNREADABLE)
        } catch (refused: CryptoRefused) {
            PreviousKey(PreviousKeySlot.Keep, PreviousKeyState.UNREADABLE)
        }
    }

    private fun verify(box: BoxPrivateKey, publicBytes: ByteArray) {
        try {
            ports.accountKeys.verifyBoxPublicKey(box, publicBytes)
        } catch (mismatch: CryptoRefused) {
            throw AuthFailure(AuthFailureReason.PUBLIC_KEY_MISMATCH)
        }
    }

    /**
     * Stores the keys under the previous slot the reply named. The slot is passed, never omitted:
     * the port's default is the safe one, but this is the one writer that decides it, so it says so.
     * A kept slot is dropped when the stored session is not the one of this account ([slotForAccount]).
     */
    private fun store(keys: AccountKeys, keyVersion: Int, previous: PreviousKeySlot, guarded: Boolean = true) {
        try {
            var slot = previous
            if (guarded && guard != null) {
                val identity = previousOf()
                guard.beforeStore(newAccountId, identity)
                slot = slotForAccount(previous, identity, newAccountId)
            }
            ports.credentials.saveKeys(keys, keyVersion, slot)
        } catch (storeFailure: Exception) {
            throw AuthFailure(AuthFailureReason.KEY_STORE_FAILED)
        }
    }

    private fun decode(text: String): ByteArray =
        try {
            Base64.getDecoder().decode(text)
        } catch (notBase64: IllegalArgumentException) {
            throw AuthFailure(AuthFailureReason.KEYS_UNREADABLE)
        }

    private fun <T> refusingUpload(block: () -> T): T = refusing(AuthFailureReason.KEY_UPLOAD_REFUSED, block)

    /** Runs [block]; a refusal of the crypto port, or a model constructor, becomes [reason]. */
    private fun <T> refusing(reason: AuthFailureReason, block: () -> T): T =
        try {
            block()
        } catch (refused: CryptoRefused) {
            throw AuthFailure(reason)
        } catch (badInput: IllegalArgumentException) {
            throw AuthFailure(reason)
        }
}

/**
 * True when a guarded sign-in of [newAccountId] replaces the session of another, known account. Only then do the
 * stored keys set no version bound. A session that is absent, unreadable or names no account gives false.
 */
internal fun replacesKnownOther(
    guard: AccountChangeGuard?,
    newAccountId: Long,
    stored: () -> PreviousIdentity,
): Boolean {
    if (guard == null || newAccountId < 1) return false
    val identity = try {
        stored()
    } catch (_: Exception) {
        return false
    }
    return identity is PreviousIdentity.Known && identity.accountId != newAccountId
}
