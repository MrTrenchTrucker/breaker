package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The account-change lifecycle at the login: commit ends a stored sign-in only after the session
 * is stored, abandon ends one that fails after the hook, an abandon that throws never replaces the
 * original failure, and a sign-in whose vault cannot be read is refused rather than cleared. The
 * rig is the key-bootstrap rig; the guard and the vault share one order list, so the order is
 * asserted, not just the counts.
 */
class LoginGuardLifecycleTest {

    @Test
    fun `commit is called once after the session is stored and never before`() {
        val kr = KeyRig()
        kr.queueBootstrap()
        val order = mutableListOf<String>()
        val guard = LoginGuardRecorder(order)
        val vault = object : SessionVault {
            override fun save(record: String) {
                order += "session.save"
                kr.sessions.save(record)
            }
            override fun load(): String? = kr.sessions.load()
            override fun clear() {
                order += "session.clear"
                kr.sessions.clear()
            }
        }
        val service = ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = vault,
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            guard = guard,
        )
        service.login("ada", testPassword())
        assertEquals(1, guard.commitCalls)
        val before = order.indexOf("guard.beforeStore")
        val saved = order.indexOf("session.save")
        val committed = order.indexOf("guard.commit")
        assertTrue("the hook precedes the session save: " + order, before in 0 until saved)
        assertTrue("the commit follows the session save: " + order, saved in 0 until committed)
    }

    @Test
    fun `abandon is called when the session save fails after the hook`() {
        val kr = KeyRig()
        kr.queueBootstrap()
        val guard = LoginGuardRecorder(mutableListOf())
        kr.sessions.saveFailure = FakeVaultRefusal()
        val service = ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = kr.sessions,
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            guard = guard,
        )
        assertThrows(FakeVaultRefusal::class.java) { service.login("ada", testPassword()) }
        assertEquals(1, guard.abandonCalls)
        assertEquals(0, guard.commitCalls)
        assertEquals(1, guard.beforeStoreCalls)
    }

    @Test
    fun `an abandon that throws does not replace the original key-store failure`() {
        // The key store refuses, so the sign-in is refused with KEY_STORE_FAILED. The guard's
        // abandon also throws, but the call site guards it: the original AuthFailure reason is
        // what reaches the caller, never the abandon's IOException.
        val kr = KeyRig()
        kr.queueBootstrap()
        val guard = LoginGuardRecorder(mutableListOf())
        guard.abandonFailure = java.io.IOException("the abandon was refused")
        kr.credentials.saveFailure = FakeVaultRefusal()
        val service = ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = kr.sessions,
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            guard = guard,
        )
        val failure = assertThrows(AuthFailure::class.java) { service.login("ada", testPassword()) }
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, failure.reason)
        assertEquals(1, guard.abandonCalls)
    }

    @Test
    fun `previousIdentity propagates a vault that cannot be read`() {
        // A vault that throws on load is not an absence: previousIdentity reads it directly, so
        // the read failure reaches the caller instead of being swallowed into None.
        val rig = Rig()
        val service = rig.service(ThrowingVault(rig.vault))
        assertThrows(VaultReadRefusal::class.java) { service.previousIdentity() }
    }

    @Test
    fun `a sign-in whose vault cannot be read is refused and clears nothing`() {
        // The previous identity is read before the hook, so a vault that cannot be read refuses
        // the sign-in with KEY_STORE_FAILED and the guard never enters: nothing is cleared.
        val kr = KeyRig()
        kr.queueBootstrap()
        val guard = LoginGuardRecorder(mutableListOf())
        val service = ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = ThrowingVault(kr.sessions),
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            guard = guard,
        )
        val failure = assertThrows(AuthFailure::class.java) { service.login("ada", testPassword()) }
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, failure.reason)
        assertEquals(0, guard.beforeStoreCalls)
    }

    private class LoginGuardRecorder(private val order: MutableList<String>) : AccountChangeGuard {
        var beforeStoreCalls = 0
        var commitCalls = 0
        var abandonCalls = 0
        var abandonFailure: Exception? = null
        private var entered = false
        override val beforeStoreEntered: Boolean get() = entered
        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            beforeStoreCalls += 1
            entered = true
            order += "guard.beforeStore"
        }
        override fun commit() {
            commitCalls += 1
            order += "guard.commit"
            entered = false
        }
        override fun abandon() {
            abandonCalls += 1
            order += "guard.abandon"
            val failure = abandonFailure
            if (failure != null) throw failure
            entered = false
        }
    }

    private class VaultReadRefusal : RuntimeException("the fake vault could not be read")

    private class ThrowingVault(private val inner: SessionVault) : SessionVault {
        override fun save(record: String) = inner.save(record)
        override fun load(): String? = throw VaultReadRefusal()
        override fun clear() = inner.clear()
    }
}