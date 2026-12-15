package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The finish of a held previous key: the converter decides the drop; every other path keeps the slot. */
class RekeyFinishTest {

    /**
     * A credential store that records every saveKeys call (the slot object and the version),
     * captures the holder it hands out, and can refuse the next write. Named here because the
     * finish tests turn on the recorded slot identity and the captured holder.
     */
    private class RecordingVault : CredentialVault {
        val savedSlots: MutableList<PreviousKeySlot> = mutableListOf()
        val savedVersions: MutableList<Int> = mutableListOf()
        var readKeysCalls: Int = 0
        var lastHolder: StoredAccountKeys? = null
        var refuseWith: Exception? = null
        private var dek: ByteArray? = null
        private var box: ByteArray? = null
        private var version: Int = -1
        private var previous: ByteArray? = null
        private var previousVersion: Int? = null

        /** Store keys without a previous key. */
        fun seed(atVersion: Int) {
            dek = keyPattern(32, 0xA0).copyOf()
            box = keyPattern(32, 0x30).copyOf()
            version = atVersion
        }

        /** Store keys with a held previous key at [heldVersion]. */
        fun seedHolding(atVersion: Int, heldPrevious: ByteArray, heldVersion: Int) {
            seed(atVersion)
            previous = heldPrevious.copyOf()
            previousVersion = heldVersion
        }

        override fun saveKeys(keys: AccountKeys, keyVersion: Int, previousSlot: PreviousKeySlot) {
            refuseWith?.let { throw it }
            savedSlots += previousSlot
            savedVersions += keyVersion
            dek = keys.dek.bytes.copyOf()
            box = keys.boxPrivateKey.copyBytes()
            version = keyVersion
            when (previousSlot) {
                is PreviousKeySlot.Keep -> Unit
                is PreviousKeySlot.Drop -> {
                    previous?.fill(0)
                    previous = null
                    previousVersion = null
                }
                is PreviousKeySlot.Set -> {
                    previous?.fill(0)
                    previous = previousSlot.bytes()
                    previousVersion = previousSlot.version
                }
            }
        }

        override fun readKeys(): StoredAccountKeys? {
            readKeysCalls += 1
            val heldDek = dek ?: return null
            val heldBox = box ?: return null
            val holder = StoredAccountKeys(
                AccountKeys(DataEncryptionKey(heldDek.copyOf()), BoxPrivateKey(heldBox.copyOf())),
                version,
                previous?.let { DataEncryptionKey(it.copyOf()) },
                previousVersion,
            )
            lastHolder = holder
            return holder
        }

        override fun wipeAll() {
            dek?.fill(0)
            box?.fill(0)
            dek = null
            box = null
            version = -1
            previous?.fill(0)
            previous = null
            previousVersion = null
        }
    }

    /** A converter that counts calls, records a copy of the previous key bytes it received, and can fail. */
    private class RecordingConverter : PendingRecordConverter {
        var calls: Int = 0
        var received: ByteArray? = null
        var result: Boolean = true
        var throwWith: Exception? = null

        override fun convertPending(previousKey: DataEncryptionKey, currentKeys: AccountKeys): Boolean {
            calls += 1
            received = previousKey.bytes.copyOf()
            throwWith?.let { throw it }
            return result
        }
    }

    /** A guard that counts beforeStore calls and tracks entry; a finish passes no guard. */
    private class CountingGuard : AccountChangeGuard {
        var beforeStoreCalls: Int = 0
        private var entered: Boolean = false

        override val beforeStoreEntered: Boolean get() = entered

        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            beforeStoreCalls += 1
            entered = true
        }

        override fun commit() {
            entered = false
        }

        override fun abandon() {
            entered = false
        }
    }

    /** One service with the key ports wired to fakes; the converter and the guard are optional. */
    private class Wiring(converter: PendingRecordConverter?, guard: AccountChangeGuard?) {
        val rig = Rig()
        val log = mutableListOf<String>()
        val accountKeys = FakeAccountKeys(log)
        val crypto = KeyFakeCrypto(log)
        val vault = RecordingVault()
        val service: ServerAuthService = ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            keyPorts = AccountKeyPorts(accountKeys, crypto, vault, converter),
            saltSource = { rig.salt },
            guard = guard,
        )
    }

    private fun assertPreviousWiped(holder: StoredAccountKeys?) {
        assertNotNull("the fake handed a holder out", holder)
        val previous = holder!!.previousDek
        assertNotNull("the held previous key came back", previous)
        assertTrue("the previous key was wiped", previous!!.bytes.all { it == 0.toByte() })
    }

    @Test
    fun `converter done drops the held slot`() {
        val converter = RecordingConverter()
        val w = Wiring(converter, null)
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        assertEquals(1, converter.calls)
        assertNotNull("the converter saw a key", converter.received)
        assertArrayEquals(keyPattern(32, 0x44), converter.received)
        assertEquals(1, w.vault.savedSlots.size)
        assertSame("the recorded slot is the Drop object", PreviousKeySlot.Drop, w.vault.savedSlots.single())
        assertEquals(3, w.vault.savedVersions.single())
    }

    @Test
    fun `converter not done keeps the slot`() {
        val converter = RecordingConverter()
        converter.result = false
        val w = Wiring(converter, null)
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.WAITING, w.service.finishUnfinishedRekey())
        assertEquals(0, w.vault.savedSlots.size)
        assertEquals(1, converter.calls)
    }

    @Test
    fun `converter failure fails the finish and keeps the slot`() {
        val converter = RecordingConverter()
        converter.throwWith = IllegalStateException("conversion failed")
        val w = Wiring(converter, null)
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.FAILED, w.service.finishUnfinishedRekey())
        assertEquals(0, w.vault.savedSlots.size)
    }

    @Test
    fun `no converter keeps the slot`() {
        val w = Wiring(null, null)
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.WAITING, w.service.finishUnfinishedRekey())
        assertEquals(0, w.vault.savedSlots.size)
    }

    @Test
    fun `no held previous key reports not held`() {
        val converter = RecordingConverter()
        val w = Wiring(converter, null)
        w.vault.seed(3)
        assertEquals(RekeyFinish.NOT_HELD, w.service.finishUnfinishedRekey())
        assertEquals(0, converter.calls)
        assertEquals(0, w.vault.savedSlots.size)
    }

    @Test
    fun `nothing stored reports not held`() {
        val w = Wiring(null, null)
        assertEquals(RekeyFinish.NOT_HELD, w.service.finishUnfinishedRekey())
    }

    @Test
    fun `no key handling reports not held and never touches the store`() {
        val rig = Rig()
        val vault = RecordingVault()
        val service = ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            keyPorts = null,
            saltSource = { rig.salt },
        )
        assertEquals(RekeyFinish.NOT_HELD, service.finishUnfinishedRekey())
        assertEquals(0, vault.readKeysCalls)
        assertEquals(0, vault.savedSlots.size)
    }

    @Test
    fun `the sign-in guard is not called on a dropped finish`() {
        val converter = RecordingConverter()
        val guard = CountingGuard()
        val w = Wiring(converter, guard)
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        assertEquals(0, guard.beforeStoreCalls)
        assertFalse("the guard never entered beforeStore", guard.beforeStoreEntered)
    }

    @Test
    fun `the held holder is wiped on every path`() {
        val done = RecordingConverter()
        val wDone = Wiring(done, null)
        wDone.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.DROPPED, wDone.service.finishUnfinishedRekey())
        assertPreviousWiped(wDone.vault.lastHolder)

        val waiting = RecordingConverter()
        waiting.result = false
        val wWaiting = Wiring(waiting, null)
        wWaiting.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.WAITING, wWaiting.service.finishUnfinishedRekey())
        assertPreviousWiped(wWaiting.vault.lastHolder)

        val failed = RecordingConverter()
        failed.throwWith = IllegalStateException("conversion failed")
        val wFailed = Wiring(failed, null)
        wFailed.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertEquals(RekeyFinish.FAILED, wFailed.service.finishUnfinishedRekey())
        assertPreviousWiped(wFailed.vault.lastHolder)
    }

    @Test
    fun `a store that refuses fails the finish and keeps the slot`() {
        val converter = RecordingConverter()
        val w = Wiring(converter, null)
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        w.vault.refuseWith = IllegalStateException("the store refused")
        val result = w.service.finishUnfinishedRekey()
        assertEquals(RekeyFinish.FAILED, result)
        assertFalse("the held slot was not reported as dropped", result == RekeyFinish.DROPPED)
    }
}
