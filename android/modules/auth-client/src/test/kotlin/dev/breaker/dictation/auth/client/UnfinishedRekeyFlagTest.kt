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
import org.junit.Assert.assertTrue
import org.junit.Test

/** The unfinished-re-key flag: a stored previous data key reports true, and the holder it read is wiped. */
class UnfinishedRekeyFlagTest {
    /**
     * A small test-only credential store, named here because no existing test fake hands a
     * previous data key back through readKeys(). It copies what it is given, hands a new holder
     * out per call, captures the holder it handed out, and counts its calls, as the port says.
     */
    private class FlagVault : CredentialVault {
        val calls: MutableList<String> = mutableListOf()
        var readKeysCalls: Int = 0
        var lastHolder: StoredAccountKeys? = null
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
            calls += "saveKeys"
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
            calls += "wipeAll"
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

    /** One service with the key ports wired to fakes, the vault a [FlagVault]. */
    private class Wiring {
        val rig = Rig()
        val log = mutableListOf<String>()
        val accountKeys = FakeAccountKeys(log)
        val crypto = KeyFakeCrypto(log)
        val vault = FlagVault()
        val service: ServerAuthService = ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            keyPorts = AccountKeyPorts(accountKeys, crypto, vault),
            saltSource = { rig.salt },
        )
    }

    private fun queueKeyed(w: Wiring, body: String) {
        w.rig.answerSaltOk()
        w.rig.http.answer(200, body)
    }

    @Test
    fun `no key ports gives a false flag and never touches the store`() {
        val rig = Rig()
        val vault = FlagVault()
        val service = ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            keyPorts = null,
            saltSource = { rig.salt },
        )
        assertFalse(service.hasUnfinishedRekey())
        assertEquals(0, vault.readKeysCalls)
    }

    @Test
    fun `a stored key with no previous key is false at both version edges`() {
        val w = Wiring()
        w.vault.seed(0)
        assertFalse("keyVersion 0 without a previous key", w.service.hasUnfinishedRekey())
        w.vault.seed(1)
        assertFalse("keyVersion 1 without a previous key", w.service.hasUnfinishedRekey())
    }

    @Test
    fun `a held previous key is true and zeros count as held`() {
        val w = Wiring()
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertTrue("a held previous key reports the flag", w.service.hasUnfinishedRekey())
        w.vault.seedHolding(3, ByteArray(32), 2)
        assertTrue("the flag tests presence, not content", w.service.hasUnfinishedRekey())
    }

    @Test
    fun `nothing stored is false`() {
        val w = Wiring()
        assertFalse(w.service.hasUnfinishedRekey())
    }

    @Test
    fun `the holder the flag read is wiped`() {
        val w = Wiring()
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        assertTrue(w.service.hasUnfinishedRekey())
        val holder = w.vault.lastHolder
        assertNotNull("the fake handed a holder out", holder)
        val previous = holder!!.previousDek
        assertNotNull("the held previous key came back", previous)
        assertTrue("the previous key was wiped", previous!!.bytes.all { it == 0.toByte() })
    }

    @Test
    fun `the flag writes nothing and sends nothing`() {
        val w = Wiring()
        w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        val callsBefore = w.vault.calls.toList()
        assertTrue(w.service.hasUnfinishedRekey())
        assertEquals("the store saw no write", callsBefore, w.vault.calls)
        assertEquals("no request was sent", 0, w.rig.http.requests.size)
    }

    @Test
    fun `a login whose previous wrap opens reports the flag true`() {
        val w = Wiring()
        val previous = w.accountKeys.wrapPreviousDek(
            DataEncryptionKey(keyPattern(32, 0x44)),
            DataEncryptionKey(keyPattern(32, 0xA0)),
            2, // keyVersion 3 -> slot version 2
        )
        queueKeyed(
            w,
            loginReplyWithKeysBody(
                "tok-k", keyWrappedDek(), keyWrappedBox(), keyPublic(), 3,
                ",\"prev_wrapped_dek\":\"" + base64Of(previous.bytes.copyOf()) + "\"",
            ),
        )
        val session = w.service.login("ada", testPassword())
        assertEquals("tok-k", session.token)
        assertTrue("the stored previous key reports the flag", w.service.hasUnfinishedRekey())
    }

    @Test
    fun `a login whose previous wrap will not open reports the flag false`() {
        val w = Wiring()
        val previous = w.accountKeys.wrapPreviousDek(
            DataEncryptionKey(keyPattern(32, 0x45)),
            DataEncryptionKey(keyPattern(32, 0xB1)),
            2, // wrapped under another key: the fake refuses it, as the real wrapper would
        )
        queueKeyed(
            w,
            loginReplyWithKeysBody(
                "tok-k", keyWrappedDek(), keyWrappedBox(), keyPublic(), 3,
                ",\"prev_wrapped_dek\":\"" + base64Of(previous.bytes.copyOf()) + "\"",
            ),
        )
        val session = w.service.login("ada", testPassword())
        assertEquals("tok-k", session.token)
        assertFalse("the unreadable wrap left no held previous key", w.service.hasUnfinishedRekey())
    }
}
