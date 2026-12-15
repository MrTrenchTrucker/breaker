package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The version-jump wipe while a previous slot is held. The wipe is the stale record's removal;
 * a held slot survives the jump, and the store that follows in the same login replaces the old
 * current keys. With no slot held the wipe happens as before, and the logout and failure wipes
 * are elsewhere and unchanged.
 */
class VersionJumpHeldSlotTest {

    /**
     * A credential store that hands the held previous key back through readKeys, the way the
     * app's vault does, and records every saveKeys and wipeAll call in order. Named because the
     * jump tests turn on whether the wipe ran and on the held key coming back.
     */
    private class HeldSlotVault : CredentialVault {
        val calls: MutableList<String> = mutableListOf()
        private var dek: ByteArray? = null
        private var box: ByteArray? = null
        private var version: Int = -1
        private var previous: ByteArray? = null
        private var previousVersion: Int? = null

        /** Store keys at [atVersion] with no held previous key. */
        fun seed(atVersion: Int) {
            dek = keyPattern(32, 0xA0).copyOf()
            box = keyPattern(32, 0x30).copyOf()
            version = atVersion
        }

        /** Store keys at [atVersion] with a held previous key at [heldVersion]. */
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

    /** One service with the key ports wired to the held-slot vault; no converter and no guard. */
    private class Wiring {
        val rig = Rig()
        val log = mutableListOf<String>()
        val accountKeys = FakeAccountKeys(log)
        val crypto = KeyFakeCrypto(log)
        val vault = HeldSlotVault()
        val service: ServerAuthService = ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            keyPorts = AccountKeyPorts(accountKeys, crypto, vault, null),
            saltSource = { rig.salt },
            guard = null,
        )
    }

    @Test
    fun `a held slot survives the version jump and the wipe is not called`() {
        val w = Wiring()
        w.vault.seedHolding(2, keyPattern(32, 0x44), 1)
        w.rig.answerSaltOk()
        w.rig.http.answer(200, keyedLoginBody("tok-k", 3))
        val session = w.service.login("ada", testPassword())
        assertEquals("login completes", "tok-k", session.token)
        assertEquals("the wipe was not called; only the store ran", listOf("saveKeys"), w.vault.calls)
        val after = w.vault.readKeys()
        try {
            assertNotNull("a record is stored", after)
            assertTrue("the held slot is still held", after!!.hasPreviousDek)
            assertArrayEquals("the held key bytes are intact", keyPattern(32, 0x44), after.previousDek!!.bytes)
        } finally {
            after?.wipe()
        }
    }

    @Test
    fun `the old current keys are replaced by the reply's keys after the jump`() {
        val w = Wiring()
        w.vault.seedHolding(2, keyPattern(32, 0x44), 1)
        w.rig.answerSaltOk()
        w.rig.http.answer(200, keyedLoginBody("tok-k", 3))
        w.service.login("ada", testPassword())
        val after = w.vault.readKeys()
        try {
            assertNotNull("a record is stored", after)
            assertEquals("the stored version is the reply's", 3, after!!.keyVersion)
            assertEquals("one store replaced the stale record", 1, w.vault.calls.count { it == "saveKeys" })
        } finally {
            after?.wipe()
        }
    }

    @Test
    fun `with no held slot the stale record is still dropped before it is replaced`() {
        val w = Wiring()
        w.vault.seed(2)
        w.rig.answerSaltOk()
        w.rig.http.answer(200, keyedLoginBody("tok-k", 3))
        w.service.login("ada", testPassword())
        assertEquals(
            "the wipe happened as before, then the store", listOf("wipeAll", "saveKeys"), w.vault.calls,
        )
        val after = w.vault.readKeys()
        try {
            assertNotNull("a record is stored", after)
            assertEquals("the reply's version is stored", 3, after!!.keyVersion)
        } finally {
            after?.wipe()
        }
    }
}
