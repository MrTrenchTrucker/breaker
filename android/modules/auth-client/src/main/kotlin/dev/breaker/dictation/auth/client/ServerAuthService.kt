package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.PreviousKeyState

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.KdfParams
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.KeyDerivation
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The account service over the HTTP port: register, login, logout and the stored session.
 * The server address is read once per call and checked before any request is sent. A session is
 * stored with the address it was made with, kept as typed. It is only returned, and only signed
 * out at the server, when the stored address is one of the configured server addresses
 * ([serverAddresses], a list that defaults to the single [baseUrl]). The password never leaves
 * the phone; only the derived auth verifier is sent. The derived keys are wiped before a call
 * returns. A new sign-in first revokes, best effort, the session the vault already holds, at
 * that session's own server. An unreadable vault gives no session. The JSON body of a request is
 * zeroed after it is sent. [currentAddressedSession] returns the address read now and the
 * session together; a caller that needs both uses it instead of pairing [currentSession] with
 * an address read at another moment.
 *
 * With [keyPorts], a login and a register also set up or open the account keys inside the one key
 * derivation, store the keys before the session, and, when a step fails after the token was
 * issued, log that token out and store nothing. A null [keyPorts] means no key handling.
 *
 * [deviceName] gives the name sent with each password sign-in, when the phone's rule accepts it;
 * the default sends none. The rule and the one retry are in [LoginSender].
 */
class ServerAuthService(
    private val baseUrl: () -> String,
    private val http: AuthHttp,
    private val keyDerivation: KeyDerivation,
    private val vault: SessionVault,
    private val keyPorts: AccountKeyPorts? = null,
    private val saltSource: () -> ByteArray = AccountRules::secureSalt,
    private val serverAddresses: () -> List<String> = { listOf(baseUrl()) },
    private val guard: AccountChangeGuard? = null,
    private val deviceName: () -> String? = { null },
) : AuthService {
    // the four calls block on the caller's thread and the port methods are not suspend, so a coroutines Mutex would need runBlocking at each site
    private val lock = ReentrantLock()
    // one finish at a time; taken before lock and never while lock is held
    private val finishing = ReentrantLock()
    private val jsonHeaders: List<Pair<String, String>> = listOf("Content-Type" to "application/json")
    private val registerParams = KdfParams(
        AccountRules.MEMORY_KIB, AccountRules.ITERATIONS, AccountRules.PARALLELISM,
        AccountRules.OUTPUT_LENGTH, AccountRules.KDF_VERSION,
    )

    /** What the last login's reply said about the previous data key; reported, never raised. */
    val lastPreviousKey: PreviousKeyState get() = ops.lastPreviousKey

    /** What the last login's reply named about the account notices; reported, never raised. */
    val lastAccountNotices: AccountNotices get() = ops.lastAccountNotices

    /**
     * How many waiting agent results could not be saved and went with the last password change;
     * reported, never raised. Zero unless that change stored the new keys.
     */
    val lastLostResults: Int get() = ops.lastLostResults

    private val ops = ServerAuthServiceOps(
        baseUrl, http, keyDerivation, vault, saltSource, jsonHeaders, registerParams, keyPorts,
        serverAddresses, guard, deviceName,
    )

    private val signOut = DeviceSignOut(baseUrl, http, serverAddresses, ops::loadOrNull)

    override fun register(username: String, password: CharArray): AuthSession =
        try {
            lock.withLock { ops.doRegister(username, password) }
        } finally {
            password.fill('\u0000')
        }

    /**
     * Register with a one-time install code. The code is a credential and travels as a parameter
     * only: it is never stored, never printed and never placed in a failure text. The lock and the
     * password wipe are the same as the two-argument [register].
     */
    override fun register(username: String, password: CharArray, installCode: String?): AuthSession =
        try {
            lock.withLock { ops.doRegister(username, password, installCode) }
        } finally {
            password.fill('\u0000')
        }

    override fun login(username: String, password: CharArray): AuthSession =
        try {
            lock.withLock { ops.doLogin(username, password) }
        } finally {
            password.fill('\u0000')
        }

    override fun logout() {
        lock.withLock { ops.doLogout() }
    }

    override fun currentSession(): AuthSession? = currentAddressedSession()?.session

    /**
     * The device list of the signed-in account, or null when nothing was sent. The stored record
     * and the address are read once, inside the lock, and the request is sent only when a
     * readable record exists and the stored address is one of the configured server addresses,
     * so a missing, undecodable or different-address record sends nothing. The bearer of the
     * stored session is the only header and there is no body. A 200 answer is decoded into rows; a
     * refusal of the token is [AuthFailureReason.BAD_CREDENTIALS]; any other status is a server
     * error. The vault is never cleared by this call.
     */
    fun devices(): List<DeviceRow>? =
        lock.withLock { ops.doDevices() }

    /**
     * Signs one device of the signed-in account out at the server. True when the server answered 204
     * (the device is now signed out), false when it answered 404 (the device was already gone), and
     * null when nothing was sent: no readable record, or a stored address that is not one of the
     * configured server addresses. A 401 is [AuthFailureReason.BAD_CREDENTIALS]; any other refusal,
     * and a failure to reach the server, is an [AuthFailure] as in [devices]. The request is a DELETE
     * with the stored bearer as its only header and no body. The vault is never cleared by this call.
     */
    fun signOutDevice(id: Long): Boolean? =
        lock.withLock { signOut.device(id) }

    /**
     * Signs every other device of the signed-in account out: the device list is read as [devices]
     * reads it, then one DELETE is sent for each row whose current flag is false, in list order, at
     * most 50 rows. A 404 for one row counts as gone and the calls go on; any other failure stops
     * the calls and is thrown. Returns the number of rows counted, or null when nothing was sent.
     * The current device is never deleted and the vault is never cleared by this call.
     */
    fun signOutOthers(): Int? =
        lock.withLock { signOut.others() }

    /**
     * Changes the password of the signed-in account: it re-keys every time (ADR-006). The stored
     * record and the address are read once, inside the lock, and the request is sent only when a
     * readable record exists, the stored address is one of the configured server addresses and the
     * stored keys open, because the request carries the old DEK wrapped under the new one.
     * While a previous data key is held the change is
     * refused before any request is sent, with the reason of a refused change. On
     * success the new keys are stored under the new version with the previous data key held as the
     * previous one; the vault is never cleared by this call, so a refusal leaves the session untouched.
     * Returns the new key version, or null when nothing was sent. Both password arrays are wiped
     * after use, as in [register] and [login].
     *
     * A change deletes the agent results that wait on the server, so [AccountKeyPorts.waitingCopies],
     * when given, saves them directly before the request. A null answer or an Exception from it
     * is a [WaitingCopiesFailure]: no request is sent, no key is stored and the session stays.
     * Results that can never be saved are counted. [acceptedLosses] is the number of them the
     * person has accepted to lose; a higher count is a [LostResultsNotAccepted], which likewise
     * sends no request, stores no key and keeps the session. [lastLostResults] says how many went
     * with the change after the new keys are stored. A result that arrives after this step is
     * deleted by the change.
     */
    fun changePassword(oldPassword: CharArray, newPassword: CharArray, acceptedLosses: Int = 0): Int? =
        try {
            lock.withLock { ops.doChangePassword(oldPassword, newPassword, acceptedLosses) }
        } finally {
            oldPassword.fill('\u0000')
            newPassword.fill('\u0000')
        }

    /**
     * Completes an admin reset: a person whose account was reset sets a new password with the
     * one-time reset code, and the account bootstraps keys exactly like a new account (ADR-018).
     * No stored session is needed and none is required. The reset code is a credential and
     * travels as a parameter only: it is never stored, never printed and never placed in a
     * failure text. The lock is the same as in [register] and [login]; both the code and the
     * password arrays are wiped after use, as in [changePassword].
     */
    fun completeReset(username: String, resetCode: CharArray, newPassword: CharArray): AuthSession =
        try {
            lock.withLock { ops.doCompleteReset(username, resetCode, newPassword) }
        } finally {
            resetCode.fill('\u0000')
            newPassword.fill('\u0000')
        }

    /**
     * The stored session together with the address read now, or null when there is no readable
     * record or the stored address is not one of the configured server addresses. The address is
     * read once, inside the lock, only when a record was loaded and decoded, and is the one
     * returned, so the pair is always consistent. With no record neither provider is called.
     * Nothing is written and no request is sent. A throw from either address provider propagates,
     * exactly as it does from [currentSession].
     */
    fun currentAddressedSession(): AddressedSession? =
        lock.withLock {
            val stored = ops.loadOrNull()?.let { SessionRecord.decode(it) }
            if (stored == null) {
                null
            } else {
                val base = baseUrl()
                if (ServerAddressMatch.oneOf(stored.server, serverAddresses())) {
                    AddressedSession(base, stored.session)
                } else {
                    null
                }
            }
        }

    /**
     * The identity of the account the stored record belongs to, read once inside the lock. A
     * seven-member record gives [PreviousIdentity.Known] carrying its account id; a legacy or a
     * corrupt record gives [PreviousIdentity.Unknown], because a previous account existed and
     * cannot be named; no record gives [PreviousIdentity.None]. This is the production caller of
     * [SessionRecord.decodeOutcome]; it writes nothing and sends no request.
     */
    fun previousIdentity(): PreviousIdentity =
        lock.withLock {
            val text = vault.load() ?: return@withLock PreviousIdentity.None
            when (val outcome = SessionRecord.decodeOutcome(text)) {
                is DecodedRecord.Session -> PreviousIdentity.Known(outcome.stored.session.accountId)
                else -> PreviousIdentity.Unknown
            }
        }

    /**
     * True when the stored account keys hold a previous data key: a re-key that is unfinished.
     * Reads the store once, inside the lock. Writes nothing and sends no request. False
     * when no key handling is configured, and when nothing is stored or the store cannot be read.
     */
    fun hasUnfinishedRekey(): Boolean =
        lock.withLock { ops.doHasUnfinishedRekey() }

    /**
     * Runs [block] under the service lock, so no other call of this service runs while it does.
     * It is for the hand-off finish, which also writes the key store and the session.
     * [block] sends no request and waits for no other thread.
     */
    fun <T> runExclusively(block: () -> T): T = lock.withLock { block() }

    /**
     * Finishes a held previous data key: the configured converter converts the records sealed
     * under it, and the held slot is dropped only when the converter reports done and the store
     * holds the keys it held before the conversion. The service lock is not held while the
     * converter runs, so the other calls do not wait for it; finishes run one at a time. The app
     * calls this after a sign-in or a password change. This service sends nothing to the server here.
     */
    fun finishUnfinishedRekey(): RekeyFinish =
        finishing.withLock { ops.doFinishUnfinishedRekey(lock) }
}
