package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.KeyEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** The stored session record of the account with [accountId]. */
internal fun sessionRecordOf(accountId: Long): String =
    ADA_RECORD.replace("\"account_id\":1}", "\"account_id\":$accountId}")

/** A stored session record that names no account. */
internal fun sessionRecordWithoutAccount(): String = ADA_RECORD.replace(",\"account_id\":1}", "}")

/** The account id of the readable record in [vault]. */
internal fun accountOf(vault: SessionVault): Long =
    (readPreviousIdentity(vault) as PreviousIdentity.Known).accountId

/** A key store that holds keys at [version], with an empty call log. */
internal fun keyStoreAt(version: Int): FakeCredentialVault {
    val store = FakeCredentialVault()
    store.saveKeys(AccountKeys(DataEncryptionKey(OLD_DATA_KEY), BoxPrivateKey(keyPattern(32, 0x44))), version)
    store.calls.clear()
    store.previousSlots.clear()
    return store
}

/**
 * A guard that keeps the account and the identity each sign-in brings, and counts how the attempts end. With
 * [refusal] set, [beforeStore] records its call and then throws it.
 */
internal class SignInGuardRecorder : AccountChangeGuard {
    val accounts: MutableList<Long> = mutableListOf()
    val identities: MutableList<PreviousIdentity> = mutableListOf()
    var commits: Int = 0
    var abandons: Int = 0
    var refusal: RuntimeException? = null
    private var entered = false
    override val beforeStoreEntered: Boolean get() = entered

    override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
        entered = true
        accounts += newAccountId
        identities += previous
        refusal?.let { throw it }
    }

    override fun commit() {
        entered = false
        commits += 1
    }

    override fun abandon() {
        entered = false
        abandons += 1
    }
}

/** A session vault as the app wires it: clearing the session also wipes the stored keys. */
internal class SignOutVault(
    private val sessions: SessionVault,
    private val keys: FakeCredentialVault,
) : SessionVault by sessions {
    override fun clear() {
        keys.wipeAll()
        sessions.clear()
    }
}

/**
 * A password sign-in on a phone that holds the keys of account 7 at version 3 and its session. The
 * version bound compares versions of one account, so another, known account signs in at any version.
 * The same account at a lower version, and a phone that cannot say whose keys it holds, are refused.
 */
class SignInAfterRefusedSessionTest {
    private val rig = Rig()
    private val keys = keyStoreAt(3)
    private val sessions = FakeSessionVault().also { it.stored = sessionRecordOf(7L) }
    private val failing = FailingVault(sessions)
    private val guard = SignInGuardRecorder()

    private fun serviceWith(guard: AccountChangeGuard?, vault: SessionVault = failing): ServerAuthService {
        val log = mutableListOf<String>()
        return ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = vault,
            keyPorts = AccountKeyPorts(FakeAccountKeys(log), KeyFakeCrypto(log), keys),
            saltSource = { rig.salt },
            guard = guard,
        )
    }

    /** Queues the answers of one sign-in of [accountId] at key version [version], and of one logout. */
    private fun answerSignIn(accountId: Long, version: Int) {
        rig.answerSaltOk()
        val reply = keyedLoginBody("tok-new", version)
        rig.http.answer(200, reply.replace("\"account_id\":1}", "\"account_id\":$accountId}"))
        rig.http.answer(204)
    }

    private fun logoutBearers(): List<String?> =
        rig.http.requests.filter { it.url == LOGOUT_URL }.map { headerValue(it, "Authorization") }

    private fun assertSignsIn(service: ServerAuthService, accountId: Long, version: Int) {
        answerSignIn(accountId, version)
        assertEquals("tok-new", service.login("eve", testPassword()).token)
        assertEquals("the session is of the new account", accountId, accountOf(sessions))
        assertEquals("tok-new", SessionRecord.decode(sessions.stored!!)!!.session.token)
        val stored = keys.readKeys()!!
        assertEquals("the keys are at the version of the reply", version, stored.keyVersion)
        assertArrayEquals("the keys are the ones of the reply", keyPattern(32, 0xA0), stored.keys.dek.bytes)
    }

    private fun assertRefused(service: ServerAuthService, accountId: Long) {
        val before = sessions.stored
        answerSignIn(accountId, 1)
        val failure = assertThrows(AuthFailure::class.java) { service.login("eve", testPassword()) }
        assertEquals(AuthFailureReason.KEY_VERSION_REGRESSED, failure.reason)
        assertEquals("nothing is saved and nothing is wiped", emptyList<String>(), keys.calls)
        assertEquals("the stored session stays", before, sessions.stored)
        assertEquals("the guard clears nothing", emptyList<Long>(), guard.accounts)
        assertEquals("the new session is logged out once", listOf<String?>("Bearer tok-new"), logoutBearers())
    }

    private fun assertGuardSawSevenThenNine() {
        assertEquals(listOf(9L), guard.accounts)
        assertEquals(7L, (guard.identities.single() as PreviousIdentity.Known).accountId)
        assertEquals("the sign-in is committed", 1, guard.commits)
        assertEquals(0, guard.abandons)
    }

    @Test
    fun `the test records name the account they are asked for, or none`() {
        assertEquals(7L, accountOf(sessions))
        sessions.stored = sessionRecordWithoutAccount()
        assertSame(PreviousIdentity.Unknown, readPreviousIdentity(sessions))
    }

    @Test
    fun `another account signs in at a lower key version`() {
        assertSignsIn(serviceWith(guard), 9L, 1)
        assertEquals("the keys are replaced in one write", listOf("saveKeys"), keys.calls)
        assertSame(PreviousKeySlot.Drop, keys.previousSlots.single())
        assertGuardSawSevenThenNine()
        assertEquals("only the earlier session is logged out", listOf<String?>("Bearer tok-out"), logoutBearers())
    }

    @Test
    fun `another account at a lower key version whose guard throws changes nothing on the phone`() {
        guard.refusal = IllegalStateException("the data of the other account is not cleared")
        answerSignIn(9L, 1)
        val service = serviceWith(guard)
        val failure = assertThrows(AuthFailure::class.java) { service.login("eve", testPassword()) }
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, failure.reason)
        assertEquals("the guard is asked, so the bound is lifted", listOf(9L), guard.accounts)
        assertEquals("nothing is saved and nothing is wiped", emptyList<String>(), keys.calls)
        val stored = keys.readKeys()!!
        assertEquals(3, stored.keyVersion)
        assertArrayEquals("the keys of account 7 stay", OLD_DATA_KEY, stored.keys.dek.bytes)
        assertEquals("the session of account 7 stays", sessionRecordOf(7L), sessions.stored)
        assertEquals("the attempt is abandoned", 1, guard.abandons)
        assertEquals(0, guard.commits)
        assertEquals("only the new session is logged out", listOf<String?>("Bearer tok-new"), logoutBearers())
    }

    @Test
    fun `the same account at a lower key version is refused`() {
        assertRefused(serviceWith(guard), 7L)
    }

    @Test
    fun `a sign-in over a session that names no account is refused`() {
        sessions.stored = sessionRecordWithoutAccount()
        assertRefused(serviceWith(guard), 9L)
    }

    @Test
    fun `a sign-in over keys without a session is refused`() {
        sessions.stored = null
        assertRefused(serviceWith(guard), 9L)
    }

    @Test
    fun `a sign-in over a session store that cannot be read is refused`() {
        failing.failLoad = IllegalStateException("the session store cannot be read")
        assertRefused(serviceWith(guard), 9L)
    }

    @Test
    fun `a sign-in without a guard is refused and reads no session`() {
        assertRefused(serviceWith(null), 9L)
        assertEquals(emptyList<String>(), sessions.calls)
    }

    @Test
    fun `a key step without an account id is refused and reads no session`() {
        val log = mutableListOf<String>()
        var asked = 0
        val flow = AccountKeyFlow(
            AccountKeyPorts(FakeAccountKeys(log), KeyFakeCrypto(log), keys),
            guard,
            0L,
            {
                asked += 1
                PreviousIdentity.Known(7L)
            },
        )
        val reply = AuthDecoder.parseLogin(keyedLoginBody("tok-new", 1))
        val failure = assertThrows(AuthFailure::class.java) {
            flow.settle(
                KeyEncryptionKey(FAKE_KEK_BYTES.copyOf()),
                FAKE_SALT_BYTES.copyOf(),
                reply,
                upload = { _, _ -> throw AssertionError("no upload") },
                relogin = { throw AssertionError("no relogin") },
                dropToken = { },
            )
        }
        assertEquals(AuthFailureReason.KEY_VERSION_REGRESSED, failure.reason)
        assertEquals("nobody asked whose session is stored", 0, asked)
        assertEquals(emptyList<String>(), keys.calls)
    }

    @Test
    fun `another account signs in at the same key version`() {
        assertSignsIn(serviceWith(guard), 9L, 3)
        assertEquals(
            "one read for the guard and one for the logout of the earlier session, none for the bound",
            listOf("load", "load"),
            sessions.calls.takeWhile { it != "save" },
        )
        assertEquals(listOf("saveKeys"), keys.calls)
        assertSame(PreviousKeySlot.Drop, keys.previousSlots.single())
        assertGuardSawSevenThenNine()
    }

    @Test
    fun `another account signs in at a higher key version`() {
        assertSignsIn(serviceWith(guard), 9L, 4)
        assertEquals("the stale record is dropped first", listOf("wipeAll", "saveKeys"), keys.calls)
        assertGuardSawSevenThenNine()
    }

    @Test
    fun `the same account signs in at a lower key version after the sign-out cleared the phone`() {
        val vault = SignOutVault(failing, keys)
        val service = serviceWith(guard, vault)
        assertRefused(service, 7L)
        vault.clear()
        assertSignsIn(service, 7L, 1)
        assertSame(PreviousIdentity.None, guard.identities.single())
    }
}
