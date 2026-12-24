package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.SealedSignInPackage
import dev.breaker.dictation.core.model.SignInAttempt
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.core.port.HandoffReceipt
import dev.breaker.dictation.core.port.HandoffReceiver

/** The longest device name, counted in code points. */
private const val MAX_NAME_POINTS = 64

/** The one status the exchange answers with when it gives a session. */
private const val OK_STATUS = 200

/** How the store section ended: stored, refused with nothing written, or failed and cleaned up. */
private enum class StoreOutcome { TAKEN, REFUSED, FAILED }

/**
 * Finishes a sign-in that the website handed over. It trades the returned code and the secret of
 * the attempt for a session and a sealed key package, opens the package with the private key of
 * the attempt, stores the keys and then the session, and wipes the attempt on every path.
 *
 * The keys are stored first and the session second. If anything fails after the server issued a
 * session, one best-effort logout of that session is sent through [logoutHttp] and nothing is
 * retried. A session the phone already holds is not revoked by the finish. Only a failed store
 * clears both stores, each in its own try, so one failure spares the other; an unreadable answer
 * or a package that will not open leaves the stores as they were and at most logs out.
 *
 * The key store and the session are written inside [exclusively]: from the read of the stored keys
 * to the commit of the guard, and the cleanup of a failed store. The app passes the lock of its
 * auth service there, so no other call of that service sees one account's keys beside another's
 * session. The exchange, the opening of the package and every logout run outside it.
 * The exchange goes through [exchangeHttp], which carries no Authorization header.
 *
 * It blocks on the network, so the caller runs it off the main thread. A Kotlin String cannot be
 * zeroed: the secret text lives in one String while the request body is built. The class holds
 * no mutable state and logs nothing.
 */
class HandoffFinish(
    private val serverAddress: () -> String,
    private val exchangeHttp: AuthHttp,
    private val logoutHttp: AuthHttp,
    private val crypto: CryptoService,
    private val credentials: CredentialVault,
    private val sessions: SessionVault,
    private val deviceName: () -> String? = { null },
    private val guard: AccountChangeGuard? = null,
    private val exclusively: (() -> Unit) -> Unit = { it() },
) : HandoffReceiver {

    override fun onHandoff(code: String, attempt: SignInAttempt): HandoffReceipt =
        try {
            finish(code, attempt)
        } catch (e: Exception) {
            HandoffReceipt.NOT_FINISHED
        } finally {
            attempt.wipe()
        }

    private fun finish(code: String, attempt: SignInAttempt): HandoffReceipt {
        if (attempt.isWiped) return HandoffReceipt.NOT_FINISHED
        val name = deviceName()
        if (name != null && !isValidDeviceName(name)) return HandoffReceipt.NOT_FINISHED
        val base = serverAddress()
        val url = exchangeUrl(base) ?: return HandoffReceipt.NOT_FINISHED
        val body = exchangeBody(code, attempt, name)
        val reply = try {
            exchangeHttp.send(
                AuthHttpRequest("POST", url, listOf("Content-Type" to "application/json"), body),
            )
        } finally {
            body.fill(0)
        }
        if (reply.status != OK_STATUS) return HandoffReceipt.NOT_FINISHED
        val text = String(reply.body, Charsets.UTF_8)
        val answer = try {
            ExchangeDecoder.parseExchange(text)
        } catch (e: Exception) {
            logout(base, ExchangeDecoder.tokenShapeIfPresent(text))
            return HandoffReceipt.NOT_FINISHED
        }
        val keys = try {
            val sealed = SealedSignInPackage(answer.sealedBytes)
            try {
                crypto.openSignInPackage(sealed, attempt.privateKey)
            } finally {
                sealed.wipe()
            }
        } catch (e: Exception) {
            logout(base, answer.session.token)
            return HandoffReceipt.NOT_FINISHED
        } finally {
            answer.sealedBytes.fill(0)
        }
        try {
            var outcome = StoreOutcome.FAILED
            exclusively { outcome = store(base, answer, keys) }
            if (outcome == StoreOutcome.TAKEN) return HandoffReceipt.TAKEN
            logout(base, answer.session.token)
            // The guard is told after the logout, under the lock again.
            if (outcome == StoreOutcome.FAILED && guard != null) exclusively { abandon(guard) }
            return HandoffReceipt.NOT_FINISHED
        } finally {
            keys.wipe()
        }
    }

    /** Writes the keys and then the session. The caller runs it inside [exclusively]; it sends nothing. */
    private fun store(base: String, answer: ExchangeAnswer, keys: AccountKeys): StoreOutcome {
        // The second writer carries the same bound as the login path, and it compares the versions
        // of one account. A record on disk at a version above the answer means the server went
        // backwards: the exchange is refused, the session the server issued is logged out best
        // effort, nothing is stored and nothing is wiped, because refusing destroys nothing. The
        // versions of another, known account say nothing about this server going back, so its
        // record does not refuse: the store below replaces it. A stored session that names no
        // account is refused, because nobody can say whose keys they are; signing out clears them.
        // A record below the answer is stale: it is dropped best effort before this one is stored.
        // The record's format is never the bound, only its version.
        val stored = try {
            credentials.readKeys()
        } catch (e: Exception) {
            null
        }
        if (stored != null) {
            try {
                if (stored.keyVersion > answer.keyVersion &&
                    !replacesKnownOther(guard, answer.session.accountId) { readPreviousIdentity(sessions) }
                ) {
                    return StoreOutcome.REFUSED
                }
                if (stored.keyVersion < answer.keyVersion) {
                    try {
                        credentials.wipeAll()
                    } catch (e: Exception) {
                        // the store below overwrites the stale record anyway
                    }
                }
            } finally {
                stored.wipe()
            }
        }
        try {
            val record = SessionRecord.encode(answer.session, base)
            // The second writer passes its previous slot explicitly. The exchange answer names
            // no previous wrap - it is not the place the field is read - so there is no completion
            // signal to justify a drop, and the slot is kept. Nothing is dropped on the strength of
            // an absence. A held key of another account is the one exception (slotForAccount).
            var slot: PreviousKeySlot = PreviousKeySlot.Keep
            if (guard != null) {
                val identity = readPreviousIdentity(sessions)
                guard.beforeStore(answer.session.accountId, identity)
                slot = slotForAccount(slot, identity, answer.session.accountId)
            }
            credentials.saveKeys(keys, answer.keyVersion, slot)
            sessions.save(record)
            try {
                guard?.commit()
            } catch (commitFailure: Exception) {
                // A failed commit must not undo a stored sign-in: the marker stays set and the
                // start-up finish heals it (owner := the stored Known session id).
            }
            return StoreOutcome.TAKEN
        } catch (e: Exception) {
            clean()
            return StoreOutcome.FAILED
        }
    }

    /** Ends a failed attempt at [guard], when its hook ran. */
    private fun abandon(guard: AccountChangeGuard) {
        if (guard.beforeStoreEntered) {
            try {
                guard.abandon()
            } catch (abandonFailure: Exception) {
                // abandon must never mask the failure that led here.
            }
        }
    }

    /** The request body; the secret bytes are zeroed as soon as the body text is built. */
    private fun exchangeBody(code: String, attempt: SignInAttempt, name: String?): ByteArray {
        val secretBytes = attempt.copySecretBytes()
        try {
            return RequestEncoder.encodeHandoffExchange(code, String(secretBytes, Charsets.US_ASCII), name)
        } finally {
            secretBytes.fill(0)
        }
    }

    /** Clears the key store and the session store, each in its own try, so one failure spares the other. */
    private fun clean() {
        try {
            credentials.wipeAll()
        } catch (e: Exception) {
            // the other store is still cleared
        }
        try {
            sessions.clear()
        } catch (e: Exception) {
            // nothing more can be done here
        }
    }

    /**
     * Revokes the session of [bearer] once, best effort, at [base]. Nothing is sent when [bearer]
     * is null or the address gives no endpoint. The reply is never read and nothing is retried.
     */
    private fun logout(base: String, bearer: String?) {
        if (bearer == null) return
        val url = AccountRules.endpoint(base, AccountRules.LOGOUT_PATH) ?: return
        try {
            logoutHttp.send(AuthHttpRequest("POST", url, listOf("Authorization" to "Bearer $bearer"), null))
        } catch (e: Exception) {
            // a failed revoke does not change the receipt
        }
    }
}

/** True for 1 to [MAX_NAME_POINTS] code points, none an ISO control character or a surrogate. */
internal fun isValidDeviceName(name: String): Boolean {
    val count = name.codePointCount(0, name.length)
    if (count < 1 || count > MAX_NAME_POINTS) return false
    var i = 0
    while (i < name.length) {
        val point = name.codePointAt(i)
        if (Character.isISOControl(point)) return false
        if (point in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code) return false
        i += Character.charCount(point)
    }
    return true
}
