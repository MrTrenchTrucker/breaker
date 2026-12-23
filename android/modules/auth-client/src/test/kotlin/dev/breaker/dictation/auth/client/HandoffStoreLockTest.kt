package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.HandoffReceipt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hand-off writes the key store and the session under the lock of the auth service, and sends
 * every request outside it. Each wait is bounded.
 */
class HandoffStoreLockTest {
    /** A hand-off finish wired to the lock of a real service over the same session vault and key store. */
    private class Wiring(
        val keys: CredentialVault = FakeCredentialVault(),
        guarded: Boolean = false,
    ) {
        val order: MutableList<String> = mutableListOf()
        val exchange = FakeAuthHttp()
        val logout = FakeAuthHttp()
        val crypto = FakeCrypto()
        val sessions = FakeSessionVault()
        val converter = HookConverter()
        private val log = mutableListOf<String>()
        val service = ServerAuthService(
            baseUrl = { BASE_URL },
            http = FakeAuthHttp(),
            keyDerivation = FakeKeyDerivation(),
            vault = sessions,
            keyPorts = AccountKeyPorts(FakeAccountKeys(log), KeyFakeCrypto(log), keys, converter),
        )
        val finish = HandoffFinish(
            serverAddress = { BASE_URL },
            exchangeHttp = exchange,
            logoutHttp = logout,
            crypto = crypto,
            credentials = keys,
            sessions = OrderedSessionVault(sessions, order),
            guard = if (guarded) OrderedGuard(order) else null,
            exclusively = { service.runExclusively(it) },
        )

        init {
            (keys as? FakeCredentialVault)?.trace = { entry -> order += entry }
            logout.beforeSend = { order += "logout" }
        }

        fun receive(body: String = bodyOf(goodMembers())): HandoffReceipt {
            exchange.answer(200, body)
            return finish.onHandoff(CODE_TEXT, makeAttempt())
        }
    }

    private class OrderedGuard(private val order: MutableList<String>) : AccountChangeGuard {
        private var entered = false
        override val beforeStoreEntered: Boolean get() = entered
        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            entered = true
            order += "guard.beforeStore"
        }
        override fun commit() {
            entered = false
            order += "guard.commit"
        }
        override fun abandon() {
            entered = false
            order += "guard.abandon"
        }
    }

    /** A key store that runs [onSecondRead] after the second read has taken its copy. */
    private class ReadHookVault(private val inner: KeepingVault) : CredentialVault by inner {
        private val reads = AtomicInteger()
        var onSecondRead: () -> Unit = {}

        override fun readKeys(): StoredAccountKeys? {
            val stored = inner.readKeys()
            if (reads.incrementAndGet() == 2) onSecondRead()
            return stored
        }
    }

    @Test
    fun `a session read between the two writes waits and then gets the new session`() {
        val w = Wiring()
        w.sessions.save(ADA_RECORD)
        val read = CountDownLatch(1)
        val seen = AtomicReference<AddressedSession?>()
        var readBetween = true
        val reader = Thread {
            seen.set(w.service.currentAddressedSession())
            read.countDown()
        }
        reader.isDaemon = true
        val inner = w.order
        val finish = HandoffFinish(
            serverAddress = { BASE_URL },
            exchangeHttp = w.exchange,
            logoutHttp = w.logout,
            crypto = w.crypto,
            credentials = w.keys,
            sessions = object : SessionVault by OrderedSessionVault(w.sessions, inner) {
                override fun save(record: String) {
                    reader.start()
                    readBetween = read.await(1, TimeUnit.SECONDS)
                    w.sessions.save(record)
                }
            },
            exclusively = { w.service.runExclusively(it) },
        )
        w.exchange.answer(200, bodyOf(goodMembers()))

        assertEquals(HandoffReceipt.TAKEN, finish.onHandoff(CODE_TEXT, makeAttempt()))
        reader.join(5000)

        assertFalse("a session read got through between the key write and the session write", readBetween)
        assertEquals(GOOD_SESSION_TEXT, seen.get()?.session?.token)
    }

    /** True when another thread gets the service lock at this moment. */
    private fun lockIsFree(service: ServerAuthService): Boolean {
        val read = CountDownLatch(1)
        val reader = Thread {
            service.currentAddressedSession()
            read.countDown()
        }
        reader.isDaemon = true
        reader.start()
        return read.await(5, TimeUnit.SECONDS)
    }

    /** Runs one hand-off and answers, for each request it sends, whether the lock is free then. */
    private fun freeAtEachRequest(w: Wiring, body: String = bodyOf(goodMembers())): List<Boolean> {
        val free = mutableListOf<Boolean>()
        w.exchange.beforeSend = { free += lockIsFree(w.service) }
        w.logout.beforeSend = { free += lockIsFree(w.service) }
        w.receive(body)
        return free
    }

    @Test
    fun `the exchange of a good hand-off runs without the lock`() {
        assertEquals(listOf(true), freeAtEachRequest(Wiring()))
    }

    @Test
    fun `the logout after an unreadable answer runs without the lock`() {
        val body = bodyOf(goodMembers().apply { remove("role") })
        assertEquals(listOf(true, true), freeAtEachRequest(Wiring(), body))
    }

    @Test
    fun `the logout after a package that does not open runs without the lock`() {
        val w = Wiring()
        w.crypto.failure = IllegalStateException("the package does not open")
        assertEquals(listOf(true, true), freeAtEachRequest(w))
    }

    @Test
    fun `the logout after a refused key version runs without the lock`() {
        val stored = KeepingVault().also { it.seed(GOOD_KEY_VERSION + 1) }
        assertEquals(listOf(true, true), freeAtEachRequest(Wiring(stored)))
    }

    @Test
    fun `the logout after a failed store runs without the lock`() {
        val w = Wiring(guarded = true)
        w.sessions.saveFailure = IllegalStateException("the session save is refused")
        assertEquals(listOf(true, true), freeAtEachRequest(w))
    }

    @Test
    fun `a hand-off that starts during the drop of a finish keeps the keys of the second person`() {
        val inner = KeepingVault().also { it.seedHolding(2, OLD_DATA_KEY, 1) }
        val vault = ReadHookVault(inner)
        val w = Wiring(vault)
        w.sessions.save(ADA_RECORD)
        val receipt = AtomicReference<HandoffReceipt?>()
        val done = CountDownLatch(1)
        var doneInsideRead = true
        val second = Thread {
            receipt.set(w.receive())
            done.countDown()
        }
        second.isDaemon = true
        vault.onSecondRead = {
            second.start()
            doneInsideRead = done.await(1, TimeUnit.SECONDS)
        }

        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        second.join(5000)

        assertFalse("the hand-off stored its keys between the read and the drop", doneInsideRead)
        assertEquals(HandoffReceipt.TAKEN, receipt.get())
        assertArrayEquals(fakeDekBytes(), vault.readKeys()!!.keys.dek.bytes)
        assertEquals(GOOD_SESSION_TEXT, w.service.currentSession()?.token)
    }

    @Test
    fun `a good hand-off writes the keys then the session between the guard calls`() {
        val w = Wiring(guarded = true)
        assertEquals(HandoffReceipt.TAKEN, w.receive())
        assertEquals(
            listOf("sessions.load", "guard.beforeStore", "keys.saveKeys", "sessions.save", "guard.commit"),
            w.order,
        )
    }

    @Test
    fun `a record of a lower key version is wiped before the store`() {
        val keys = FakeCredentialVault()
        val w = Wiring(keys)
        assertEquals(HandoffReceipt.TAKEN, w.receive(bodyOf(goodMembers().apply { put("key_version", "1") })))
        w.order.clear()

        assertEquals(HandoffReceipt.TAKEN, w.receive())

        assertEquals(listOf("keys.wipeAll", "keys.saveKeys", "sessions.save"), w.order)
    }

    @Test
    fun `a refused key version logs out and writes nothing`() {
        val w = Wiring()
        assertEquals(HandoffReceipt.TAKEN, w.receive())
        w.order.clear()

        val lower = bodyOf(goodMembers().apply { put("key_version", "1") })
        assertEquals(HandoffReceipt.NOT_FINISHED, w.receive(lower))

        assertEquals(listOf("logout"), w.order)
    }

    @Test
    fun `a failed session save cleans, logs out and then ends the guard attempt`() {
        val w = Wiring(guarded = true)
        w.sessions.saveFailure = IllegalStateException("the session save is refused")
        assertEquals(HandoffReceipt.NOT_FINISHED, w.receive())
        assertEquals(
            listOf(
                "sessions.load", "guard.beforeStore", "keys.saveKeys", "sessions.save",
                "keys.wipeAll", "sessions.clear", "logout", "guard.abandon",
            ),
            w.order,
        )
    }

    @Test
    fun `a failed key save cleans and logs out`() {
        val keys = FakeCredentialVault().also { it.saveFailure = IllegalStateException("the key save is refused") }
        val w = Wiring(keys)
        assertEquals(HandoffReceipt.NOT_FINISHED, w.receive())
        assertEquals(listOf("keys.saveKeys", "keys.wipeAll", "sessions.clear", "logout"), w.order)
    }

    @Test
    fun `a package that does not open only logs out`() {
        val w = Wiring()
        w.crypto.failure = IllegalStateException("the package does not open")
        assertEquals(HandoffReceipt.NOT_FINISHED, w.receive())
        assertEquals(listOf("logout"), w.order)
    }

    @Test
    fun `an exchange that is refused writes nothing and sends no logout`() {
        val w = Wiring()
        w.exchange.answer(401, "")
        assertEquals(HandoffReceipt.NOT_FINISHED, w.finish.onHandoff(CODE_TEXT, makeAttempt()))
        assertTrue(w.order.isEmpty())
    }
}
