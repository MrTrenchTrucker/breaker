package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.PreviousKeyState
import dev.breaker.dictation.core.model.StoredAccountKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** A login whose reply holds the wrapped keys: they are opened, checked and stored, or nothing is stored. */
class KeyUnwrapTest {
    private fun queueKeyed(kr: KeyRig, body: String) {
        kr.rig.answerSaltOk()
        kr.http.answer(200, body)
    }

    private fun keyedBody(
        dek: ByteArray = keyWrappedDek(),
        box: ByteArray = keyWrappedBox(),
        pub: ByteArray = keyPublic(),
    ): String = loginReplyWithKeysBody("tok-k", dek, box, pub, 3)

    private fun flipped(bytes: ByteArray, index: Int): ByteArray {
        val copy = bytes.copyOf()
        copy[index] = (copy[index].toInt() xor 1).toByte()
        return copy
    }

    /** Salt, login and one logout with the given token were sent, and nothing was stored. */
    private fun assertRefusedClean(kr: KeyRig, case: String, token: String) {
        assertEquals(case + ": requests", listOf(SALT_URL, LOGIN_URL, LOGOUT_URL), kr.urls())
        assertEquals(case + ": logouts", listOf<String?>("Bearer " + token), kr.logoutBearers())
        assertEquals(case + ": session vault calls", emptyList<String>(), kr.sessions.calls)
        assertNull(case + ": session record", kr.sessions.stored)
        assertNull(case + ": stored keys", kr.credentials.readKeys())
        assertFalse(case + ": session.save was logged", kr.log.contains("session.save"))
    }

    @Test
    fun `a login with keys unwraps verifies and stores them and sends no keys POST`() {
        val kr = KeyRig()
        queueKeyed(kr, keyedLoginBody("tok-k", 3))
        val session = kr.login()
        assertEquals(listOf(SALT_URL, LOGIN_URL), kr.urls())
        val expected = listOf(
            "http POST " + SALT_URL, "http POST " + LOGIN_URL, "unwrapDek", "unwrapBoxPrivateKey",
            "verifyBoxPublicKey", "keys.saveKeys", "session.save",
        )
        assertEquals("keyed login call log", expected, kr.log)
        assertKeysStored(kr, 3)
        assertEquals("tok-k", session.token)
    }

    @Test
    fun `a wrong box public key is PUBLIC_KEY_MISMATCH with nothing stored and one logout`() {
        val kr = KeyRig()
        queueKeyed(kr, keyedBody(pub = keyPattern(32, 0x71)))
        val thrown = kr.failure()
        // this case passes the unwrap steps and is refused by the public key check only
        assertEquals(AuthFailureReason.PUBLIC_KEY_MISMATCH, thrown.reason)
        assertEquals("The stored account key does not match its public key.", thrown.message)
        assertTrue("verifyBoxPublicKey was not reached: " + kr.log, kr.log.contains("verifyBoxPublicKey"))
        assertFalse("keys were stored after a mismatch", kr.log.contains("keys.saveKeys"))
        assertRefusedClean(kr, "public key mismatch", "tok-k")
        val message = thrown.message ?: ""
        val secrets = listOf(keyPattern(32, 0xA0), keyPattern(32, 0x30), keyWrappedDek(), keyWrappedBox())
        for (secret in secrets) {
            assertFalse("the message holds key text", message.contains(base64Of(secret)))
        }
    }

    @Test
    fun `a wrapped data key with one byte changed is KEYS_UNREADABLE with nothing stored`() {
        val kr = KeyRig()
        queueKeyed(kr, keyedBody(dek = flipped(keyWrappedDek(), 40)))
        val thrown = kr.failure()
        // this case is refused by the crypto port's unwrapDek; the box steps are never reached
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, thrown.reason)
        assertEquals("The account keys could not be opened.", thrown.message)
        assertTrue("unwrapDek was not reached: " + kr.log, kr.log.contains("unwrapDek"))
        assertFalse("the box key was opened", kr.log.contains("unwrapBoxPrivateKey"))
        assertRefusedClean(kr, "changed data key", "tok-k")
    }

    @Test
    fun `a wrapped box key with one byte changed is KEYS_UNREADABLE with nothing stored`() {
        val kr = KeyRig()
        queueKeyed(kr, keyedBody(box = flipped(keyWrappedBox(), 40)))
        val thrown = kr.failure()
        // this case is refused by the account key port's unwrapBoxPrivateKey; the public key is never checked
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, thrown.reason)
        assertTrue("unwrapBoxPrivateKey was not reached: " + kr.log, kr.log.contains("unwrapBoxPrivateKey"))
        assertFalse("the public key was checked", kr.log.contains("verifyBoxPublicKey"))
        assertRefusedClean(kr, "changed box key", "tok-k")
    }

    @Test
    fun `a wrapped data key that is not base64 is KEYS_UNREADABLE`() {
        val kr = KeyRig()
        val boxText = base64Of(keyWrappedBox())
        queueKeyed(kr, loginReplyWithKeyTexts("tok-k", "!!!!", boxText, base64Of(keyPublic()), 3))
        val thrown = kr.failure()
        // this case is refused by the base64 decode in the flow; no port is called
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, thrown.reason)
        assertFalse("a port was called: " + kr.log, kr.log.contains("unwrapDek"))
        assertRefusedClean(kr, "not base64", "tok-k")
    }

    @Test
    fun `a valid key text with a space or newline or bang is KEYS_UNREADABLE and nothing stored`() {
        val members = listOf("data key", "box key", "box public key")
        // the second junk is a backslash and an n, so the JSON reply decodes it to a newline
        val junks = listOf(" ", "\\n", "!")
        for (member in members.indices) {
            for (junk in junks) {
                val case = members[member] + " with junk '" + junk + "'"
                val texts = mutableListOf(
                    base64Of(keyWrappedDek()), base64Of(keyWrappedBox()), base64Of(keyPublic()),
                )
                texts[member] = texts[member].substring(0, 8) + junk + texts[member].substring(8)
                val kr = KeyRig()
                queueKeyed(kr, loginReplyWithKeyTexts("tok-k", texts[0], texts[1], texts[2], 3))
                val thrown = kr.failure()
                assertEquals(case, AuthFailureReason.KEYS_UNREADABLE, thrown.reason)
                val ports = listOf("unwrapDek", "unwrapBoxPrivateKey", "verifyBoxPublicKey", "keys.saveKeys")
                for (port in ports) {
                    assertFalse(case + ": " + port + " was called: " + kr.log, kr.log.contains(port))
                }
                assertRefusedClean(kr, case, "tok-k")
            }
        }
    }

    @Test
    fun `a box public key of four bangs is KEYS_UNREADABLE and not PUBLIC_KEY_MISMATCH`() {
        val kr = KeyRig()
        val dekText = base64Of(keyWrappedDek())
        val boxText = base64Of(keyWrappedBox())
        queueKeyed(kr, loginReplyWithKeyTexts("tok-k", dekText, boxText, "!!!!", 3))
        val thrown = kr.failure()
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, thrown.reason)
        assertFalse("the public key was checked: " + kr.log, kr.log.contains("verifyBoxPublicKey"))
        assertFalse("the data key was opened: " + kr.log, kr.log.contains("unwrapDek"))
        assertRefusedClean(kr, "four bangs", "tok-k")
    }

    @Test
    fun `a failing key store is KEY_STORE_FAILED with no session saved and one logout`() {
        val kr = KeyRig()
        kr.credentials.saveFailure = FakeVaultRefusal()
        queueKeyed(kr, keyedLoginBody("tok-k", 3))
        val thrown = kr.failure()
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, thrown.reason)
        assertEquals("The account keys could not be stored on this phone.", thrown.message)
        assertEquals(listOf("saveKeys"), kr.credentials.calls)
        assertFalse("the session was saved", kr.log.contains("session.save"))
        assertEquals(emptyList<String>(), kr.sessions.calls)
        assertEquals(listOf(SALT_URL, LOGIN_URL, LOGOUT_URL), kr.urls())
        assertEquals(listOf<String?>("Bearer tok-k"), kr.logoutBearers())
    }


    // The three named tests that replace the one this file carried. Each names what
    // the reply said about the previous data key, and each is red on the unfixed code first: with no
    // keyFakePreviousWrap helper, an unwrapPreviousDek that throws and no previous slot on the save,
    // the first on the kept slot, the second on the missing previous key and the third by
    // refusing a login that must complete.

    @Test
    fun `a reply naming no previous wrap completes the re-key and keeps the previous slot`() {
        val kr = KeyRig()
        queueKeyed(kr, keyedLoginBody("tok-k", 3))
        val service = kr.service()
        val session = service.login("ada", testPassword())
        assertEquals("tok-k", session.token)
        assertEquals("no logout was sent", listOf(SALT_URL, LOGIN_URL), kr.urls())
        assertEquals("the previous slot was kept", listOf(PreviousKeySlot.Keep), kr.credentials.previousSlots)
        assertEquals("the reported state", PreviousKeyState.COMPLETE, service.lastPreviousKey)
        assertKeysStored(kr, 3)
    }

    @Test
    fun `a previous wrap that opens is stored one version below the current`() {
        val kr = KeyRig()
        val previous = kr.accountKeys.wrapPreviousDek(
            DataEncryptionKey(keyPattern(32, 0x44)),
            DataEncryptionKey(keyPattern(32, 0xA0)),
            2, // keyVersion 3 -> slot version 2
        )
        queueKeyed(
            kr,
            loginReplyWithKeysBody(
                "tok-k", keyWrappedDek(), keyWrappedBox(), keyPublic(), 3,
                ",\"prev_wrapped_dek\":\"" + base64Of(previous.bytes.copyOf()) + "\"",
            ),
        )
        val service = kr.service()
        service.login("ada", testPassword())
        val slot = kr.credentials.previousSlots.single()
        assertTrue("the previous key was written, not dropped", slot is PreviousKeySlot.Set)
        val stored = slot as PreviousKeySlot.Set
        assertEquals("the previous version", 2, stored.version)
        assertEquals("the key length", 32, stored.size)
        stored.useDek { opened -> assertArrayEquals(keyPattern(32, 0x44), opened) }
        assertKeysStored(kr, 3)
        assertEquals("the reported state", PreviousKeyState.STORED, service.lastPreviousKey)
    }

    @Test
    fun `a previous wrap that will not open leaves the stored previous key alone and the login completes`() {
        val kr = KeyRig()
        // The setup login gets its own token. Both logins in this rig must not carry the same one:
        // revokePrevious revokes the session an earlier login stored, and that logout lands inside
        // the window the pin below watches, so with one shared token the rig's own revocation is
        // indistinguishable from the defect - no version of the code could pass it.
        queueKeyed(
            kr,
            loginReplyWithKeysBody(
                "tok-a", keyWrappedDek(), keyWrappedBox(), keyPublic(), 3,
                ",\"prev_wrapped_dek\":\"" + base64Of(
                    kr.accountKeys.wrapPreviousDek(
                        DataEncryptionKey(keyPattern(32, 0x44)),
                        DataEncryptionKey(keyPattern(32, 0xA0)),
                        2, // keyVersion 3 -> slot version 2
                    ).bytes.copyOf(),
                ) + "\"",
            ),
        )
        kr.service().login("ada", testPassword())
        queueKeyed(
            kr,
            loginReplyWithKeysBody(
                "tok-k", keyWrappedDek(), keyWrappedBox(), keyPublic(), 3,
                ",\"prev_wrapped_dek\":\"" + base64Of(
                    // wrapped under another key: the fake refuses it, as the real wrapper would
                    kr.accountKeys.wrapPreviousDek(
                        DataEncryptionKey(keyPattern(32, 0x45)),
                        DataEncryptionKey(keyPattern(32, 0xB1)),
                        2, // keyVersion 3 -> slot version 2 (version mismatch also fails)
                    ).bytes.copyOf(),
                ) + "\"",
            ),
        )
        val service = kr.service()
        // Attribution, not absence. This rig logs in twice, and a later
        // login revokes the session an earlier one stored (revokePrevious, after the reply), so a
        // logout in the tail is the rig's design and not this defect. The defect would be a logout
        // of the token this caller was just handed, because then the session handed out is already
        // invalid - so the pin is that no logout in this login's own window carries tok-k.
        val logoutsBefore = kr.logoutBearers().size
        val session = service.login("ada", testPassword())
        assertEquals("the login completed", "tok-k", session.token)
        assertTrue(
            "no logout caused by the previous-key handling revoked the token the caller holds",
            kr.logoutBearers().drop(logoutsBefore).none { it == "Bearer tok-k" },
        )
        assertEquals("the slot was kept", PreviousKeySlot.Keep, kr.credentials.previousSlots.last())
        assertEquals("the stored previous version is untouched", 2, kr.credentials.previousVersionHeld)
        kr.credentials.previousDekCopy()?.let { assertArrayEquals(keyPattern(32, 0x44), it) }
        assertKeysStored(kr, 3)
        assertEquals("the reported state", PreviousKeyState.UNREADABLE, service.lastPreviousKey)
    }

    // Two tests for the drop rule: the held slot is dropped only after the converter reports
    // done, and kept when it reports false. The login half of the rule - an absent wrap keeps
    // the held slot - is the re-pointed test above. The fake credential vault hands
    // a holder out without the held previous key (its readKeys builds the holder from the current
    // keys only), so these tests drive the flow's finish directly with a held holder, the way
    // KeyWipeTest drives AccountKeyFlow; the service-level finish, with a vault that hands the
    // holder out, is covered by RekeyFinishTest.

    /** The keys and the held previous key the finish tests use: the fakes' own fake material. */
    private fun heldKeys(): StoredAccountKeys =
        StoredAccountKeys(
            AccountKeys(DataEncryptionKey(keyPattern(32, 0xA0)), BoxPrivateKey(keyPattern(32, 0x30))),
            3,
            DataEncryptionKey(keyPattern(32, 0x44)),
            2,
        )

    /** Seeds the vault with version-3 keys and a held previous key at version 2; returns the slot. */
    private fun seedHeldSlot(kr: KeyRig): PreviousKeySlot.Set {
        val slot = PreviousKeySlot.Set(2, keyPattern(32, 0x44))
        kr.credentials.saveKeys(
            AccountKeys(DataEncryptionKey(keyPattern(32, 0xA0)), BoxPrivateKey(keyPattern(32, 0x30))),
            3,
            slot,
        )
        return slot
    }

    /** A record converter that reports [done] and counts its calls. */
    private class StubConverter(private val done: Boolean) : PendingRecordConverter {
        var calls = 0

        override fun convertPending(previousKey: DataEncryptionKey, currentKeys: AccountKeys): Boolean {
            calls += 1
            return done
        }
    }

    @Test
    fun `the held slot is dropped after the converter reports done`() {
        val kr = KeyRig()
        seedHeldSlot(kr)
        val converter = StubConverter(true)
        val flow = AccountKeyFlow(kr.ports)
        val held = heldKeys()
        val result = try {
            flow.finishHeld(held, converter)
        } finally {
            held.wipe()
        }
        assertEquals(RekeyFinish.DROPPED, result)
        assertEquals("the converter ran once", 1, converter.calls)
        assertEquals("one slot per write: the seed and the drop", 2, kr.credentials.previousSlots.size)
        assertSame(
            "the second write is the Drop object",
            PreviousKeySlot.Drop,
            kr.credentials.previousSlots.last(),
        )
        assertEquals("no previous version is held", -1, kr.credentials.previousVersionHeld)
        assertNull("the held key bytes are gone", kr.credentials.previousDekCopy())
    }

    @Test
    fun `the held slot is kept when the converter reports false`() {
        val kr = KeyRig()
        val seeded = seedHeldSlot(kr)
        val converter = StubConverter(false)
        val flow = AccountKeyFlow(kr.ports)
        val held = heldKeys()
        val result = try {
            flow.finishHeld(held, converter)
        } finally {
            held.wipe()
        }
        assertEquals(RekeyFinish.WAITING, result)
        assertEquals("the converter ran once", 1, converter.calls)
        assertEquals("nothing else was written", 1, kr.credentials.previousSlots.size)
        assertSame(
            "the seeded slot is still what was written",
            seeded,
            kr.credentials.previousSlots.single(),
        )
        assertEquals("the held version is untouched", 2, kr.credentials.previousVersionHeld)
        kr.credentials.previousDekCopy()?.let { assertArrayEquals(keyPattern(32, 0x44), it) }
    }
}
