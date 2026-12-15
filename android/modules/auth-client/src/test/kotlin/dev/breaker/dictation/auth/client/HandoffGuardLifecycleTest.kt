package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.CipherText
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.EncryptedText
import dev.breaker.dictation.core.model.KeyEncryptionKey
import dev.breaker.dictation.core.model.SealedSignInPackage
import dev.breaker.dictation.core.model.SignInAttempt
import dev.breaker.dictation.core.model.SignInPrivateKey
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.model.WrappedDek
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.core.port.HandoffReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The account-change lifecycle at the hand-off: commit ends a stored sign-in only after the
 * session save, abandon ends a failed one only when the hook ran, an abandon that throws still
 * sends the logout and wipes, and a failing commit never undoes a stored sign-in. The guard and the session vault share one order list, so the order
 * of the calls is asserted, not just their counts. Each test owns its fakes.
 */
class HandoffGuardLifecycleTest {

    private val sessionText = "fake-lifecycle-session-token-0123456789abcA"

    @Test
    fun `commit is called once after the session save and never before`() {
        val order = mutableListOf<String>()
        val guard = LifecycleGuard(order)
        val sessions = LifecycleSessions(order, null)
        val finish = finishFor(guard, sessions, 200)
        assertEquals(HandoffReceipt.TAKEN, finish.onHandoff("code", wipingAttempt()))
        assertEquals(1, guard.commitCalls)
        assertEquals(1, guard.beforeStoreCalls)
        val before = order.indexOf("guard.beforeStore")
        val saved = order.indexOf("session.save")
        val committed = order.indexOf("guard.commit")
        assertTrue("the hook precedes the session save: " + order, before in 0 until saved)
        assertTrue("the commit follows the session save: " + order, saved in 0 until committed)
    }

    @Test
    fun `abandon is called when the session save fails after the hook`() {
        val order = mutableListOf<String>()
        val guard = LifecycleGuard(order)
        val sessions = LifecycleSessions(order, IllegalStateException("the fake vault was told to refuse"))
        val finish = finishFor(guard, sessions, 200)
        assertEquals(HandoffReceipt.NOT_FINISHED, finish.onHandoff("code", wipingAttempt()))
        assertEquals(1, guard.abandonCalls)
        assertEquals(0, guard.commitCalls)
        assertEquals(1, guard.beforeStoreCalls)
    }

    @Test
    fun `abandon is not called when the refusal happens before the hook`() {
        val order = mutableListOf<String>()
        val guard = LifecycleGuard(order)
        val sessions = LifecycleSessions(order, null)
        val finish = finishFor(guard, sessions, 401)
        assertEquals(HandoffReceipt.NOT_FINISHED, finish.onHandoff("code", wipingAttempt()))
        assertEquals(0, guard.abandonCalls)
        assertEquals(0, guard.beforeStoreCalls)
        assertEquals(0, guard.commitCalls)
    }

    @Test
    fun `a failing commit does not undo the stored sign-in`() {
        val order = mutableListOf<String>()
        val guard = LifecycleGuard(order)
        guard.commitFailure = IllegalStateException("the marker delete was refused")
        val sessions = LifecycleSessions(order, null)
        val finish = finishFor(guard, sessions, 200)
        assertEquals(HandoffReceipt.TAKEN, finish.onHandoff("code", wipingAttempt()))
        assertEquals(1, sessions.saveCalls)
        assertEquals(1, guard.commitCalls)
    }

    @Test
    fun `an abandon that throws still sends the logout and wipes the keys`() {
        // The session save fails after the hook, so the finish cleans and logs out; the guard's
        // abandon also throws, but it runs after the cleanup and is guarded: both the exchange
        // and the logout go out (two sends) and the keys are wiped regardless.
        val order = mutableListOf<String>()
        val guard = LifecycleGuard(order)
        guard.abandonFailure = java.io.IOException("the abandon was refused")
        val sessions = LifecycleSessions(order, IllegalStateException("the session save was refused"))
        val http = LifecycleHttp(200)
        val credentials = LifecycleCredentials()
        val finish = HandoffFinish(
            { "https://box.example" }, http, http, LifecycleCrypto(), credentials, sessions, guard = guard,
        )
        assertEquals(HandoffReceipt.NOT_FINISHED, finish.onHandoff("code", wipingAttempt()))
        assertEquals(1, guard.abandonCalls)
        assertEquals(2, http.requests.size)
        assertEquals(1, credentials.wipeCalls)
    }

    private fun finishFor(guard: LifecycleGuard, sessions: LifecycleSessions, status: Int): HandoffFinish {
        val http = LifecycleHttp(status)
        return HandoffFinish(
            { "https://box.example" },
            http,
            http,
            LifecycleCrypto(),
            LifecycleCredentials(),
            sessions,
            guard = guard,
        )
    }

    private class LifecycleGuard(private val order: MutableList<String>) : AccountChangeGuard {
        var beforeStoreCalls = 0
        var commitCalls = 0
        var abandonCalls = 0
        var commitFailure: RuntimeException? = null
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
            val failure = commitFailure
            if (failure != null) throw failure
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

    private class LifecycleSessions(
        private val order: MutableList<String>,
        private val saveFailure: RuntimeException?,
    ) : SessionVault {
        var saveCalls = 0
        override fun save(record: String) {
            order += "session.save"
            saveCalls += 1
            if (saveFailure != null) throw saveFailure
        }
        override fun load(): String? = null
        override fun clear() {}
    }

    private class LifecycleHttp(private val status: Int) : AuthHttp {
        val requests = mutableListOf<AuthHttpRequest>()
        override fun send(request: AuthHttpRequest): AuthHttpReply {
            requests += request
            return AuthHttpReply(status, exchangeBody().toByteArray())
        }
    }

    private class LifecycleCredentials : CredentialVault {
        var saveCalls = 0
        var wipeCalls = 0
        override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: dev.breaker.dictation.core.model.PreviousKeySlot) {
            saveCalls += 1
        }
        override fun readKeys(): StoredAccountKeys? = null
        override fun wipeAll() {
            wipeCalls += 1
        }
    }

    private class LifecycleCrypto : CryptoService {
        override fun openSignInPackage(
            sealedPackage: SealedSignInPackage,
            signInPrivateKey: SignInPrivateKey,
        ): AccountKeys = AccountKeys(DataEncryptionKey(ByteArray(32) { 3 }), BoxPrivateKey(ByteArray(32) { 4 }))
        override fun unwrapDek(wrappedDek: WrappedDek, kek: KeyEncryptionKey): DataEncryptionKey =
            DataEncryptionKey(ByteArray(32) { 5 })
        override fun encrypt(plaintext: String, dek: DataEncryptionKey, aad: ByteArray): CipherText =
            CipherText(plaintext.toByteArray(Charsets.UTF_8), ByteArray(12), ByteArray(16))
        override fun decrypt(cipherText: CipherText, dek: DataEncryptionKey, aad: ByteArray): String =
            String(cipherText.ciphertext, Charsets.UTF_8)
        override fun toEncryptedText(cipherText: CipherText): EncryptedText =
            throw UnsupportedOperationException("not reached")
    }

    private fun exchangeBody(): String =
        "{\"token\":\"" + sessionText + "\",\"role\":\"user\",\"key_version\":0," +
            "\"sealed_package\":\"aGVsbG8=\",\"username\":\"alice\",\"account_id\":1}"

    private fun wipingAttempt(): SignInAttempt =
        SignInAttempt(sessionText.toByteArray(), SignInPrivateKey(ByteArray(32) { 1 }), ByteArray(32) { 2 }, sessionText)
}
