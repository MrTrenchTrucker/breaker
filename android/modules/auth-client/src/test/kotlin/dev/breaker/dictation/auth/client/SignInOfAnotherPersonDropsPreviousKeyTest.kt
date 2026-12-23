package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.port.HandoffReceipt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A held previous data key belongs to the account of the stored session. A sign-in of another account, by password
 * or by the website hand-off, stores its keys without it, also at the same key version. A sign-in of the same
 * account keeps it.
 */
class SignInOfAnotherPersonDropsPreviousKeyTest {
    private val heldKey: ByteArray get() = keyPattern(32, 0x44)
    private val keys = KeepingVault().also { it.seedHolding(GOOD_KEY_VERSION, heldKey, GOOD_KEY_VERSION - 1) }
    private val sessions = FakeSessionVault()

    private class RecordingGuard : AccountChangeGuard {
        val seen: MutableList<PreviousIdentity> = mutableListOf()
        override val beforeStoreEntered: Boolean get() = seen.isNotEmpty()
        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            seen += previous
        }
        override fun commit() = Unit
        override fun abandon() = Unit
    }

    /** The session record of the account with [accountId]. */
    private fun recordOf(accountId: Long): String =
        ADA_RECORD.replace("\"account_id\":1}", "\"account_id\":$accountId}")

    /** A password sign-in; the login reply names account 1 and no previous key. */
    private fun login(guard: AccountChangeGuard?) {
        val rig = Rig()
        val log = mutableListOf<String>()
        rig.answerSaltOk()
        rig.http.answer(200, keyedLoginBody("tok-k", GOOD_KEY_VERSION))
        val service = ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = sessions,
            keyPorts = AccountKeyPorts(FakeAccountKeys(log), KeyFakeCrypto(log), keys),
            saltSource = { rig.salt },
            guard = guard,
        )
        assertEquals("tok-k", service.login("ada", testPassword()).token)
    }

    /** A website hand-off; the exchange answer names account 7. */
    private fun handOff(guard: AccountChangeGuard?) {
        val exchange = FakeAuthHttp()
        exchange.answer(200, bodyOf(goodMembers()))
        val finish = HandoffFinish(
            serverAddress = { BASE_URL },
            exchangeHttp = exchange,
            logoutHttp = FakeAuthHttp(),
            crypto = FakeCrypto(),
            credentials = keys,
            sessions = sessions,
            guard = guard,
        )
        assertEquals(HandoffReceipt.TAKEN, finish.onHandoff(CODE_TEXT, makeAttempt()))
    }

    private fun assertHeldKeyIsGone() {
        val stored = keys.readKeys()
        assertNotNull("the new keys are stored", stored)
        assertFalse("the key of the other person is gone", stored!!.hasPreviousDek)
        assertSame(PreviousKeySlot.Drop, keys.slots.single())
    }

    private fun assertHeldKeyIsKept() {
        val stored = keys.readKeys()
        assertNotNull("the new keys are stored", stored)
        assertTrue("the held key is kept", stored!!.hasPreviousDek)
        assertArrayEquals(heldKey, stored.previousDek!!.bytes)
        assertSame(PreviousKeySlot.Keep, keys.slots.single())
    }

    @Test
    fun `the test record names the account it is asked for`() {
        sessions.save(recordOf(9L))
        assertEquals(9L, (readPreviousIdentity(sessions) as PreviousIdentity.Known).accountId)
    }

    @Test
    fun `a password sign-in of another account at the same version holds no previous key`() {
        sessions.save(recordOf(9L))
        val guard = RecordingGuard()
        login(guard)
        assertHeldKeyIsGone()
        assertEquals("the guard is told once", 1, guard.seen.size)
        assertEquals(9L, (guard.seen.single() as PreviousIdentity.Known).accountId)
    }

    @Test
    fun `a password sign-in of the same account keeps the previous key`() {
        sessions.save(recordOf(1L))
        login(RecordingGuard())
        assertHeldKeyIsKept()
    }

    @Test
    fun `a password sign-in over a session that cannot be read holds no previous key`() {
        sessions.save("not a session record")
        login(RecordingGuard())
        assertHeldKeyIsGone()
    }

    @Test
    fun `a password sign-in with no stored session keeps the previous key`() {
        login(RecordingGuard())
        assertHeldKeyIsKept()
    }

    @Test
    fun `a hand-off of another account at the same version holds no previous key`() {
        sessions.save(recordOf(1L))
        val guard = RecordingGuard()
        handOff(guard)
        assertHeldKeyIsGone()
        assertEquals("the guard is told once", 1, guard.seen.size)
    }

    @Test
    fun `a hand-off of the same account keeps the previous key`() {
        sessions.save(recordOf(7L))
        handOff(RecordingGuard())
        assertHeldKeyIsKept()
    }

    @Test
    fun `a sign-in after one that stored its keys and no session holds no key of the first person`() {
        // The keys of account 7 are stored and the process ends before its session is: the session names account 1.
        sessions.save(recordOf(1L))
        val stopped = object : SessionVault by sessions {
            override fun save(record: String): Unit = throw ProcessEnds()
        }
        val exchange = FakeAuthHttp()
        exchange.answer(200, bodyOf(goodMembers()))
        val finish = HandoffFinish(
            serverAddress = { BASE_URL },
            exchangeHttp = exchange,
            logoutHttp = FakeAuthHttp(),
            crypto = FakeCrypto(),
            credentials = keys,
            sessions = stopped,
            guard = RecordingGuard(),
        )
        try {
            finish.onHandoff(CODE_TEXT, makeAttempt())
        } catch (ended: ProcessEnds) {
            assertHeldKeyIsGone()
            return
        }
        throw AssertionError("the hand-off did not stop at the session save")
    }

    /** Stands for the end of the process: no handler of the code catches it. */
    private class ProcessEnds : Error("the process ends here")
}
