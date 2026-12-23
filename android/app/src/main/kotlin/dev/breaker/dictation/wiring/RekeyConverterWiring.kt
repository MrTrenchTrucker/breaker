package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PendingRecordConverter
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.auth.client.WaitingCopies
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.core.port.HandoffReceipt
import dev.breaker.dictation.core.port.HandoffReceiver
import dev.breaker.dictation.elapsedMillisNow
import dev.breaker.dictation.sync.RekeyPassCounts

/**
 * The total time the rekey finish may spend between its first round and the start of any further round.
 * It is checked before each round, so a round that starts in time may end after it.
 */
internal const val REKEY_FINISH_DEADLINE_MS: Long = 30_000L

/**
 * The sync pass of a held previous key. Each round re-seals at most 50 records, so
 * 20 rounds (the default [maxRounds]) cover 1000 records in one finish; more waits for the next finish.
 * At round 20 with records still left the answer is false: a silent wait, with no throw.
 *
 * [pass] is asked once for each finish and gives its round function, or null when there is nothing to run it
 * with; a round that answers null ends the run with false. The keys the port passes in are not used here: the key port
 * inside the sync module holds them.
 *
 * The deadline ([deadlineMs], counted by [now] from the start of the finish) is checked between rounds only:
 * before each round, once the deadline has passed no further round starts. A round that is already running
 * still ends by its own transport limits (connect 10 s and read 30 s for each call), so the total can pass
 * the deadline by one round. After the deadline the answer is false: a silent wait, with no throw and no line,
 * and the rest is retried at the next start of the app or the next sign-in.
 */
internal class RekeyPendingConverter(
    private val pass: () -> (() -> RekeyPassCounts?)?,
    private val maxRounds: Int = 20,
    private val now: () -> Long = ::elapsedMillisNow,
    private val deadlineMs: Long = REKEY_FINISH_DEADLINE_MS,
) : PendingRecordConverter {

    override fun convertPending(previousKey: DataEncryptionKey, currentKeys: AccountKeys): Boolean {
        val run = pass() ?: return false
        val start = now()
        repeat(maxRounds) {
            if (now() - start >= deadlineMs) return false
            val counts = run() ?: return false
            if (counts.left == 0) return true
            if (counts.converted == 0) return false
        }
        return false
    }
}

/**
 * The finish of a held previous key, run after a sign-in, a password change and at app start: it asks the service whether one is held and, if so,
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
 * The finish of a held previous key at app start, on [background], never on the caller. With a sign-in or a
 * sign-out clear unfinished it runs nothing and a later start or sign-in finishes the key. [finish] sends
 * no request when no previous key is held.
 */
internal fun finishRekeyAtStart(markers: ClearMarkers, background: Background, finish: () -> Unit) {
    background.submit {
        if (!markers.signInClearMarkerIsSet() && !markers.signOutClearMarkerIsSet()) finish()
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
 * The auth service the sign-in form uses, with [after] behind it: a password sign-in or a register that returns a
 * session runs [after] once, when the inner call has returned. A failed one runs nothing.
 */
internal class SignedInAuthService(
    private val inner: AuthService,
    private val after: () -> Unit,
) : AuthService by inner {
    override fun login(username: String, password: CharArray): AuthSession =
        inner.login(username, password).also { after() }

    override fun register(username: String, password: CharArray): AuthSession =
        inner.register(username, password).also { after() }

    override fun register(username: String, password: CharArray, installCode: String?): AuthSession =
        inner.register(username, password, installCode).also { after() }
}

/**
 * The rekey parts the root holds. [newPass], [pass], [waiting] and [afterSignIn] are read at call time, so the
 * app can set them after the root is built.
 */
internal class RekeyWiring(private val makeCrypto: () -> CryptoService, private val auth: () -> ServerAuthService) {
    /** The one round function that the default [newPass] hands out; unset, it answers null. */
    var pass: () -> RekeyPassCounts? = { null }

    /**
     * Gives the round function of one finish, or null when nothing can run; the app sets it after the root is
     * built, so that each finish gets a pass of its own. Unset, it hands out [pass].
     */
    var newPass: () -> (() -> RekeyPassCounts?)? = { pass }

    /**
     * The step that saves the waiting agent results before a password change; the app sets it after the root is
     * built. It answers null to stop the change, or how many results can never be saved and would be lost. The
     * default has nothing to convert.
     */
    var waiting: () -> Int? = { 0 }

    /** The port the auth service calls before a password change; it reads [waiting] on every call. */
    val waitingCopies: WaitingCopies = WaitingCopies { waiting() }

    /**
     * What the app does after every sign-in that succeeds: a password sign-in, a register, a taken website return
     * and a completed reset. A password change that is done on this phone runs it too. It runs on the thread of that
     * call, which is a background one, and after [finish] where that runs: this may start a drain, and the older rows
     * are re-sealed before it. The app sets it after the root is built.
     */
    var afterSignIn: () -> Unit = {}

    /** The one crypto service of the sign-in paths: built on first use, shared by the hand-off finish and the auth service. */
    val crypto: CryptoService by lazy { makeCrypto() }

    val converter: PendingRecordConverter = RekeyPendingConverter({ newPass() })

    val finish: () -> Unit = { finishRekeyOf(auth())() }

    /** Runs [afterSignIn] once. A throw in it is swallowed, so it never fails the sign-in. */
    fun signedIn() {
        try {
            afterSignIn()
        } catch (ignored: Exception) {
            // Silent on purpose: the sign-in itself succeeded.
        }
    }

    fun handoff(inner: HandoffReceiver): HandoffReceiver = finishingHandoff(finishingHandoff(inner, finish), this::signedIn)
}
