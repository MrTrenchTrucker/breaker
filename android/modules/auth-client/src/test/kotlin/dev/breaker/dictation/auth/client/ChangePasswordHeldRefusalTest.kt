package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The password both arrays carry; the change checks no length, so one value serves old and new. */
private const val CHANGE_PW = "password1234"

/**
 * The change-password refusal while a previous key is held. The change is refused before any
 * request is sent, with the reason of a refused change; the store, the session
 * and the key version are untouched, and the holder the call handed out is wiped. With nothing
 * held the change proceeds and its first request is the salt call. No added reason and no added
 * sentence.
 */
class ChangePasswordHeldRefusalTest {

    /**
     * A credential store that hands the held previous key back through readKeys, keeps the holder
     * it handed out, and records every saveKeys and wipeAll call. Named because the refusal tests
     * turn on the captured holder and on the zero counts.
     */
    private class HeldVault : CredentialVault {
        val calls: MutableList<String> = mutableListOf()
        var lastHolder: StoredAccountKeys? = null
        private var dek: ByteArray? = null
        private var box: ByteArray? = null
        private var version: Int = -1
        private var previous: ByteArray? = null
        private var previousVersion: Int? = null

        /** Store keys at [atVersion] with a held previous key at [heldVersion]. */
        fun seedHolding(atVersion: Int, heldPrevious: ByteArray, heldVersion: Int) {
            dek = keyPattern(32, 0xA0).copyOf()
            box = keyPattern(32, 0x30).copyOf()
            version = atVersion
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

    /** One service wired to the held vault; the session vault is the rig's own, which counts calls. */
    private class Wiring {
        val rig = Rig()
        val log = mutableListOf<String>()
        val accountKeys = FakeAccountKeys(log)
        val crypto = KeyFakeCrypto(log)
        val vault = HeldVault()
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

    /** A wiring with a stored session record and, when [held], a held previous key in the vault. */
    private fun seatedWiring(held: Boolean): Wiring {
        val w = Wiring()
        w.rig.vault.save(ADA_RECORD)
        if (held) w.vault.seedHolding(3, keyPattern(32, 0x44), 2)
        return w
    }

    /** The five counts the refusal must leave alone: requests, store writes, store wipes, session. */
    private fun counts(w: Wiring): List<Int> = listOf(
        w.rig.http.requests.size,
        w.vault.calls.count { it == "saveKeys" },
        w.vault.calls.count { it == "wipeAll" },
        w.rig.vault.calls.count { it == "save" },
        w.rig.vault.calls.count { it == "clear" },
    )

    @Test
    fun `a held previous key refuses the change with the refused reason`() {
        val w = seatedWiring(held = true)
        val failure = assertThrows(AuthFailure::class.java) {
            w.service.changePassword(CHANGE_PW.toCharArray(), CHANGE_PW.toCharArray())
        }
        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, failure.reason)
        assertEquals("The password change was refused.", failure.message)
    }

    @Test
    fun `a held previous key sends no request and leaves store and session untouched`() {
        val w = seatedWiring(held = true)
        val before = counts(w)
        assertThrows(AuthFailure::class.java) {
            w.service.changePassword(CHANGE_PW.toCharArray(), CHANGE_PW.toCharArray())
        }
        assertEquals("the refused change altered a count", before, counts(w))
    }

    @Test
    fun `both password arrays are wiped after the refused change`() {
        val w = seatedWiring(held = true)
        val old = CHANGE_PW.toCharArray()
        val fresh = CHANGE_PW.toCharArray()
        assertEquals(CHANGE_PW.length, old.size)
        assertThrows(AuthFailure::class.java) { w.service.changePassword(old, fresh) }
        assertTrue("the old password array was not wiped", old.all { it.toInt() == 0 })
        assertTrue("the new password array was not wiped", fresh.all { it.toInt() == 0 })
    }

    @Test
    fun `the held holder the call handed out is wiped`() {
        val w = seatedWiring(held = true)
        assertThrows(AuthFailure::class.java) {
            w.service.changePassword(CHANGE_PW.toCharArray(), CHANGE_PW.toCharArray())
        }
        val handed = w.vault.lastHolder
        assertNotNull("the vault handed a holder out", handed)
        val held = handed!!.previousDek
        assertNotNull("the held previous key came back", held)
        assertTrue("the held previous key was not wiped", held!!.bytes.all { it.toInt() == 0 })
    }

    @Test
    fun `with nothing held the change proceeds and sends the salt request first`() {
        val w = Wiring()
        w.rig.answerSaltOk()
        w.rig.http.answer(200, keyedLoginBody("tok-t", 1))
        w.service.login("ada", testPassword())
        val before = w.rig.http.requests.size
        w.rig.answerSaltOk()
        w.rig.http.answer(200, keysReplyBody(2))
        val version = w.service.changePassword(CHANGE_PW.toCharArray(), CHANGE_PW.toCharArray())
        assertEquals("the change stored the reply's version", 2, version)
        assertEquals(
            "the first request of the change is the salt call",
            SALT_URL,
            w.rig.http.requests[before].url,
        )
    }

    @Test
    fun `no key ports refuse the change before any request`() {
        val w = Wiring()
        val noPorts = ServerAuthService(
            baseUrl = { w.rig.base },
            http = w.rig.http,
            keyDerivation = w.rig.keys,
            vault = w.rig.vault,
            keyPorts = null,
            saltSource = { w.rig.salt },
        )
        val failure = assertThrows(AuthFailure::class.java) {
            noPorts.changePassword(CHANGE_PW.toCharArray(), CHANGE_PW.toCharArray())
        }
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, failure.reason)
        assertEquals(0, w.rig.http.requests.size)
    }
}
