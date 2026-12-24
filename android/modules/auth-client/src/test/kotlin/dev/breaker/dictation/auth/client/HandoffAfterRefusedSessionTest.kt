package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.port.HandoffReceipt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A website hand-off on a phone that holds the keys of account 7 at version 3 and its session. The
 * version bound compares versions of one account, so another, known account signs in at any version.
 * The same account at a lower version, and a phone that cannot say whose keys it holds, are refused.
 */
class HandoffAfterRefusedSessionTest {
    private val exchange = FakeAuthHttp()
    private val logout = FakeAuthHttp()
    private val keys = keyStoreAt(3)
    private val sessions = FakeSessionVault().also { it.stored = sessionRecordOf(7L) }
    private val failing = FailingVault(sessions)
    private val guard = SignInGuardRecorder()

    /** One hand-off whose answer names [accountId] at key version [version]. */
    private fun handOff(
        accountId: Long,
        version: Int,
        guard: AccountChangeGuard? = this.guard,
        vault: SessionVault = failing,
    ): HandoffReceipt {
        val members = goodMembers()
        members["account_id"] = accountId.toString()
        members["key_version"] = version.toString()
        exchange.answer(200, bodyOf(members))
        logout.answer(204)
        val finish = HandoffFinish(
            serverAddress = { BASE_URL },
            exchangeHttp = exchange,
            logoutHttp = logout,
            crypto = FakeCrypto(),
            credentials = keys,
            sessions = vault,
            guard = guard,
        )
        return finish.onHandoff(CODE_TEXT, makeAttempt())
    }

    private fun assertStored(accountId: Long, version: Int) {
        assertEquals("the session is of the new account", accountId, accountOf(sessions))
        assertEquals(GOOD_SESSION_TEXT, SessionRecord.decode(sessions.stored!!)!!.session.token)
        val stored = keys.readKeys()!!
        assertEquals("the keys are at the version of the answer", version, stored.keyVersion)
        assertArrayEquals("the keys are the ones of the package", fakeDekBytes(), stored.keys.dek.bytes)
    }

    /** Checks a refused hand-off: [before] is the session record it must leave in place. */
    private fun assertRefused(before: String?, receipt: HandoffReceipt) {
        assertEquals(HandoffReceipt.NOT_FINISHED, receipt)
        assertEquals("nothing is saved and nothing is wiped", emptyList<String>(), keys.calls)
        assertEquals("the stored session stays", before, sessions.stored)
        assertEquals("the guard clears nothing", emptyList<Long>(), guard.accounts)
        assertEquals(
            "the new session is logged out once",
            listOf<String?>("Bearer $GOOD_SESSION_TEXT"),
            logout.requests.map { headerValue(it, "Authorization") },
        )
    }

    private fun assertGuardSawSevenThenNine() {
        assertEquals(listOf(9L), guard.accounts)
        assertEquals(7L, (guard.identities.single() as PreviousIdentity.Known).accountId)
        assertEquals("the sign-in is committed", 1, guard.commits)
        assertEquals(0, guard.abandons)
    }

    @Test
    fun `another account signs in at a lower key version`() {
        assertEquals(HandoffReceipt.TAKEN, handOff(9L, 1))
        assertStored(9L, 1)
        assertEquals("the keys are replaced in one write", listOf("saveKeys"), keys.calls)
        assertSame(PreviousKeySlot.Drop, keys.previousSlots.single())
        assertGuardSawSevenThenNine()
        assertEquals("nobody is logged out", 0, logout.requests.size)
    }

    @Test
    fun `another account at a lower key version whose guard throws leaves no keys and no session`() {
        guard.refusal = IllegalStateException("the data of the other account is not cleared")
        assertEquals(HandoffReceipt.NOT_FINISHED, handOff(9L, 1))
        assertEquals("the guard is asked, so the bound is lifted", listOf(9L), guard.accounts)
        // A failed store clears both stores, whoever they belong to, so account 7 is signed out here.
        assertEquals("nothing is saved and the keys are wiped", listOf("wipeAll"), keys.calls)
        assertNull("no keys are left", keys.readKeys())
        assertNull("no session is left", sessions.stored)
        assertEquals("the attempt is abandoned", 1, guard.abandons)
        assertEquals(0, guard.commits)
        assertEquals(
            "only the new session is logged out",
            listOf<String?>("Bearer $GOOD_SESSION_TEXT"),
            logout.requests.map { headerValue(it, "Authorization") },
        )
    }

    @Test
    fun `the same account at a lower key version is refused`() {
        assertRefused(sessionRecordOf(7L), handOff(7L, 1))
    }

    @Test
    fun `a hand-off over a session that names no account is refused`() {
        sessions.stored = sessionRecordWithoutAccount()
        assertRefused(sessionRecordWithoutAccount(), handOff(9L, 1))
    }

    @Test
    fun `a hand-off over keys without a session is refused`() {
        sessions.stored = null
        assertRefused(null, handOff(9L, 1))
    }

    @Test
    fun `a hand-off over a session store that cannot be read is refused`() {
        failing.failLoad = IllegalStateException("the session store cannot be read")
        assertRefused(sessionRecordOf(7L), handOff(9L, 1))
    }

    @Test
    fun `a hand-off without a guard is refused and reads no session`() {
        assertRefused(sessionRecordOf(7L), handOff(9L, 1, guard = null))
        assertEquals(emptyList<String>(), sessions.calls)
    }

    @Test
    fun `another account signs in at the same key version and the session is read once`() {
        assertEquals(HandoffReceipt.TAKEN, handOff(9L, 3))
        assertEquals("the bound asks for no identity", listOf("load", "save"), sessions.calls)
        assertStored(9L, 3)
        assertEquals(listOf("saveKeys"), keys.calls)
        assertSame(PreviousKeySlot.Drop, keys.previousSlots.single())
        assertGuardSawSevenThenNine()
    }

    @Test
    fun `another account signs in at a higher key version`() {
        assertEquals(HandoffReceipt.TAKEN, handOff(9L, 4))
        assertStored(9L, 4)
        assertEquals("the stale record is dropped first", listOf("wipeAll", "saveKeys"), keys.calls)
        assertGuardSawSevenThenNine()
    }

    @Test
    fun `the same account signs in at a lower key version after the sign-out cleared the phone`() {
        val vault = SignOutVault(failing, keys)
        assertRefused(sessionRecordOf(7L), handOff(7L, 1, vault = vault))
        vault.clear()
        assertEquals(HandoffReceipt.TAKEN, handOff(7L, 1, vault = vault))
        assertStored(7L, 1)
        assertSame(PreviousIdentity.None, guard.identities.single())
    }
}
