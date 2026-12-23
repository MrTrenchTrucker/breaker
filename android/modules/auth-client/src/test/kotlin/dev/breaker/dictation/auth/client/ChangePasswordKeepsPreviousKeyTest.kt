package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The data key held before a change; it differs from the key the fake maker gives. */
internal val OLD_DATA_KEY: ByteArray get() = keyPattern(32, 0x11)

/** The data key the fake maker gives a change. */
internal val NEW_DATA_KEY: ByteArray get() = keyPattern(32, 0xA0)

/**
 * A key store that hands a held previous key back through readKeys and takes a previous key only
 * at a version from 1 to below the current one, as the app's sealed file does.
 */
internal class KeepingVault : CredentialVault {
    val slots: MutableList<PreviousKeySlot> = mutableListOf()
    var saveFailure: RuntimeException? = null
    private var dek: ByteArray? = null
    private var box: ByteArray? = null
    private var version: Int = -1
    private var previous: ByteArray? = null
    private var previousVersion: Int? = null

    fun seed(atVersion: Int, dataKey: ByteArray = OLD_DATA_KEY) {
        dek = dataKey.copyOf()
        box = keyPattern(32, 0x30)
        version = atVersion
        previous = null
        previousVersion = null
    }

    fun seedHolding(atVersion: Int, heldPrevious: ByteArray, heldVersion: Int, dataKey: ByteArray = NEW_DATA_KEY) {
        seed(atVersion, dataKey)
        previous = heldPrevious.copyOf()
        previousVersion = heldVersion
    }

    override fun saveKeys(keys: AccountKeys, keyVersion: Int, previousSlot: PreviousKeySlot) {
        slots += previousSlot
        saveFailure?.let { throw it }
        if (previousSlot is PreviousKeySlot.Set) {
            require(previousSlot.version >= 1 && previousSlot.version < keyVersion) { "bad previous version" }
        }
        dek = keys.dek.bytes.copyOf()
        box = keys.boxPrivateKey.copyBytes()
        version = keyVersion
        when (previousSlot) {
            is PreviousKeySlot.Keep -> Unit
            is PreviousKeySlot.Drop -> {
                previous = null
                previousVersion = null
            }
            is PreviousKeySlot.Set -> {
                previous = previousSlot.bytes()
                previousVersion = previousSlot.version
            }
        }
    }

    override fun readKeys(): StoredAccountKeys? {
        val heldDek = dek ?: return null
        val heldBox = box ?: return null
        return StoredAccountKeys(
            AccountKeys(DataEncryptionKey(heldDek.copyOf()), BoxPrivateKey(heldBox.copyOf())),
            version,
            previous?.let { DataEncryptionKey(it.copyOf()) },
            previousVersion,
        )
    }

    override fun wipeAll() {
        dek = null
        box = null
        version = -1
        previous = null
        previousVersion = null
    }
}

/** A converter that records what it is given, runs [onRun], then fails or answers [result]. */
internal class HookConverter : PendingRecordConverter {
    var calls: Int = 0
    var result: Boolean = true
    var failure: RuntimeException? = null
    var onRun: () -> Unit = { }
    var previousSeen: ByteArray? = null
    var currentSeen: ByteArray? = null

    override fun convertPending(previousKey: DataEncryptionKey, currentKeys: AccountKeys): Boolean {
        calls += 1
        previousSeen = previousKey.bytes.copyOf()
        currentSeen = currentKeys.dek.bytes.copyOf()
        onRun()
        failure?.let { throw it }
        return result
    }
}

/** A signed-in service over a [KeepingVault] and a [HookConverter]. */
internal class KeepingWiring {
    val rig = Rig()
    private val log = mutableListOf<String>()
    val vault = KeepingVault()
    val converter = HookConverter()
    val service = ServerAuthService(
        baseUrl = { rig.base },
        http = rig.http,
        keyDerivation = rig.keys,
        vault = rig.vault,
        keyPorts = AccountKeyPorts(FakeAccountKeys(log), KeyFakeCrypto(log), vault, converter),
        saltSource = { rig.salt },
    )

    init {
        rig.vault.save(ADA_RECORD)
    }

    /** Changes the password against a server that answers the salt call and then [version]. */
    fun change(version: Int): Int? {
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(version))
        return service.changePassword("old-password-1".toCharArray(), "new-password-1".toCharArray())
    }
}

/** A password change keeps the data key it replaces until the finish has converted the records. */
class ChangePasswordKeepsPreviousKeyTest {
    private fun assertHeld(w: KeepingWiring, key: ByteArray, atVersion: Int) {
        val stored = w.vault.readKeys()!!
        assertEquals(atVersion, stored.previousKeyVersion)
        assertArrayEquals(key, stored.previousDek!!.bytes)
    }

    private fun assertNothingHeld(w: KeepingWiring) {
        assertNull(w.vault.readKeys()!!.previousDek)
    }

    private fun assertSlotWiped(slot: PreviousKeySlot) {
        assertTrue("the change wrote a previous key", slot is PreviousKeySlot.Set)
        assertTrue("the slot bytes are not wiped", (slot as PreviousKeySlot.Set).bytes().all { it == 0.toByte() })
    }

    @Test
    fun `a change stores the new keys with the previous data key held at the previous version`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        assertEquals(2, w.change(2))
        val stored = w.vault.readKeys()!!
        assertEquals(2, stored.keyVersion)
        assertArrayEquals(NEW_DATA_KEY, stored.keys.dek.bytes)
        assertHeld(w, OLD_DATA_KEY, 1)
        assertEquals("the new keys and the held key are written together", 1, w.vault.slots.size)
    }

    @Test
    fun `the finish after a change converts with the previous key and drops it when done`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.change(2)
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        assertArrayEquals(OLD_DATA_KEY, w.converter.previousSeen)
        assertArrayEquals(NEW_DATA_KEY, w.converter.currentSeen)
        assertNothingHeld(w)
        assertFalse(w.service.hasUnfinishedRekey())
    }

    @Test
    fun `a finish that is not done keeps the key and a second finish goes on`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.change(2)
        w.converter.result = false
        assertEquals(RekeyFinish.WAITING, w.service.finishUnfinishedRekey())
        assertHeld(w, OLD_DATA_KEY, 1)
        w.converter.result = true
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        assertEquals(2, w.converter.calls)
        assertNothingHeld(w)
    }

    @Test
    fun `a finish that throws keeps the key and a second finish goes on`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.change(2)
        w.converter.failure = IllegalStateException("conversion failed")
        assertEquals(RekeyFinish.FAILED, w.service.finishUnfinishedRekey())
        assertHeld(w, OLD_DATA_KEY, 1)
        w.converter.failure = null
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        assertNothingHeld(w)
    }

    @Test
    fun `a second change is refused while the key is held and possible after the finish`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.change(2)
        val requests = w.rig.http.requests.size
        val refused = assertThrows(AuthFailure::class.java) {
            w.service.changePassword("new-password-1".toCharArray(), "third-password".toCharArray())
        }
        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, refused.reason)
        assertEquals(requests, w.rig.http.requests.size)
        assertHeld(w, OLD_DATA_KEY, 1)
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        assertEquals(3, w.change(3))
        assertHeld(w, NEW_DATA_KEY, 2)
    }

    @Test
    fun `a refused change leaves the store untouched`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.rig.answerSaltOk()
        w.rig.http.answer(401, "")
        assertThrows(AuthFailure::class.java) {
            w.service.changePassword("old-password-1".toCharArray(), "new-password-1".toCharArray())
        }
        assertEquals(0, w.vault.slots.size)
        assertEquals(1, w.vault.readKeys()!!.keyVersion)
        assertArrayEquals(OLD_DATA_KEY, w.vault.readKeys()!!.keys.dek.bytes)
        assertNothingHeld(w)
    }

    @Test
    fun `the slot bytes are wiped after a stored change`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.change(2)
        assertSlotWiped(w.vault.slots.single())
    }

    @Test
    fun `a failed save is the key store failure and the slot bytes are wiped`() {
        val w = KeepingWiring()
        w.vault.seed(1)
        w.vault.saveFailure = RuntimeException("disk full")
        val failure = assertThrows(AuthFailure::class.java) { w.change(2) }
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, failure.reason)
        assertSlotWiped(w.vault.slots.single())
    }

    @Test
    fun `a stored version of zero is changed with no previous key`() {
        val w = KeepingWiring()
        w.vault.seed(0)
        assertEquals(1, w.change(1))
        assertSame(PreviousKeySlot.Keep, w.vault.slots.single())
        assertNothingHeld(w)
    }
}
