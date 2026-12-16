package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PendingRecordConverter
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.core.port.HandoffReceipt
import dev.breaker.dictation.core.port.HandoffReceiver
import dev.breaker.dictation.sync.RekeyPassCounts

/**
 * The sync pass of a held previous key, run after a sign-in. Each round re-seals at most 50 records, so
 * 20 rounds (the default [maxRounds]) cover 1000 records in one sign-in; more waits for the next sign-in.
 * At round 20 with records still left the answer is false: a silent wait, with no throw.
 *
 * [pass] gives the current round function, or null when the sync side is not known now; a round that
 * answers null ends the run with false. The keys the port passes in are not used here: the key port
 * inside the sync module holds them.
 */
internal class RekeyPendingConverter(
    private val pass: () -> (() -> RekeyPassCounts?)?,
    private val maxRounds: Int = 20,
) : PendingRecordConverter {

    override fun convertPending(previousKey: DataEncryptionKey, currentKeys: AccountKeys): Boolean {
        val run = pass() ?: return false
        repeat(maxRounds) {
            val counts = run() ?: return false
            if (counts.left == 0) return true
            if (counts.converted == 0) return false
        }
        return false
    }
}

/**
 * The finish of a held previous key, run after a sign-in: it asks the service whether one is held and, if so,
 * finishes it. The answer is ignored: a wait or a failure is silent, with no line and no log. Any runtime
 * exception is swallowed, so a finish that fails never fails the sign-in.
 */
internal fun finishRekeyOf(auth: ServerAuthService): () -> Unit = {
    try {
        if (auth.hasUnfinishedRekey()) {
            auth.finishUnfinishedRekey()
        }
    } catch (ignored: RuntimeException) {
        // Silent on purpose: the held key stays for the next sign-in.
    }
}

/**
 * The auth service the sign-in form uses: a password sign-in that succeeds runs [finish] once, after the inner
 * login has returned. A failed login runs nothing. Every other method, register included, is the inner one's.
 */
internal class RekeyFinishingAuthService(
    private val inner: AuthService,
    private val finish: () -> Unit,
) : AuthService by inner {
    override fun login(username: String, password: CharArray): AuthSession {
        val session = inner.login(username, password)
        finish()
        return session
    }
}

/**
 * The hand-off receiver with the rekey finish after it: [finish] runs once, after the inner receiver, and only
 * when the receipt is TAKEN. The receipt is returned unchanged; a throw from the inner receiver skips [finish].
 */
internal fun finishingHandoff(inner: HandoffReceiver, finish: () -> Unit): HandoffReceiver =
    HandoffReceiver { code, attempt ->
        val receipt = inner.onHandoff(code, attempt)
        if (receipt == HandoffReceipt.TAKEN) finish()
        receipt
    }

/**
 * The rekey parts the root holds. [pass] is read at call time, so the app can set it after the root is built.
 */
internal class RekeyWiring(private val makeCrypto: () -> CryptoService, private val auth: () -> ServerAuthService) {
    /** The sync pass of a held previous key; the app sets it after the root is built. */
    var pass: () -> RekeyPassCounts? = { null }

    /** The one crypto service of the sign-in paths: built on first use, shared by the hand-off finish and the auth service. */
    val crypto: CryptoService by lazy { makeCrypto() }

    val converter: PendingRecordConverter = RekeyPendingConverter({ pass })

    val finish: () -> Unit = { finishRekeyOf(auth())() }

    fun handoff(inner: HandoffReceiver): HandoffReceiver = finishingHandoff(inner, finish)
}
