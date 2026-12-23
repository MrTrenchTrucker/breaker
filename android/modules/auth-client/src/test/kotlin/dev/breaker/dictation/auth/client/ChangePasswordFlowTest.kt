package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.KdfParams
import dev.breaker.dictation.core.model.KdfRefusal
import dev.breaker.dictation.core.model.KdfRefused
import dev.breaker.dictation.core.model.PreviousKeySlot
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHANGE_URL = "https://box.example/v1/auth/change-password"
private const val OLD_TEXT = "old-pass-phrase-of-ada"
private const val NEW_TEXT = "new-pass-phrase-of-ada"

/** The change-password call: what it reads, what it sends, what it stores, and every refusal. */
class ChangePasswordFlowTest {
    /** A rig that signed in and holds keys at version 1, ready for a change attempt. */
    private fun signedIn(): KeyRig {
        val rig = KeyRig()
        rig.queueBootstrap()
        rig.login()
        return rig
    }

    private fun changeRequest(rig: KeyRig, after: Int): AuthHttpRequest =
        rig.http.requests.drop(after).last { it.url == CHANGE_URL }

    private fun change(rig: KeyRig): Int? =
        rig.service().changePassword(OLD_TEXT.toCharArray(), NEW_TEXT.toCharArray())

    @Test
    fun `a change sends the salt request then the change request with the stored bearer`() {
        val rig = signedIn()
        val before = rig.http.requests.size
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        assertEquals(2, change(rig))
        assertEquals(listOf(SALT_URL, CHANGE_URL), rig.urls().drop(before))
        val sent = changeRequest(rig, before)
        assertEquals("POST", sent.method)
        assertEquals(
            listOf("Content-Type" to "application/json", "Authorization" to "Bearer tok-1"),
            sent.headers,
        )
    }

    @Test
    fun `the body carries the ten members the server's contract names`() {
        val rig = signedIn()
        val storedBefore = rig.credentials.readKeys()!!
        // Copied before the call: production wipes the stored keys and the new DEK in its
        // finallys, so nothing is read from a key object after the change.
        val oldDekBytes = storedBefore.keys.dek.bytes.copyOf()
        val storedVersion = storedBefore.keyVersion
        val before = rig.http.requests.size
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        change(rig)
        // The previous-dek member, asserted from the request body per the manager's recipe:
        // [0x51,0,0,0] + the new DEK + the old DEK + the version, big-endian. The new DEK
        // comes back out of the body's own new_wrapped_dek through the fake unwrap.
        val sentText = bodyText(changeRequest(rig, before))
        val prev = java.util.Base64.getDecoder().decode(
            sentText.substringAfter("\"prev_wrapped_dek\":\"").substringBefore('"'),
        )
        assertEquals("the aad tag byte", 0x51.toByte(), prev[0])
        assertArrayEquals("the old dek the previous slot carries", oldDekBytes, prev.copyOfRange(36, 68))
        assertArrayEquals(
            "the stored version, big-endian",
            byteArrayOf(
                (storedVersion shr 24).toByte(), (storedVersion shr 16).toByte(),
                (storedVersion shr 8).toByte(), storedVersion.toByte(),
            ),
            prev.copyOfRange(68, 72),
        )
        val newFromWrap = keyFakeUnwrap(
            java.util.Base64.getDecoder().decode(
                sentText.substringAfter("\"new_wrapped_dek\":\"").substringBefore('"'),
            ),
            FAKE_KEK_BYTES, KEY_DEK_MASK,
        )
        assertArrayEquals("the new dek in the previous blob", newFromWrap, prev.copyOfRange(4, 36))
        val expectedPrev = base64Of(
            byteArrayOf(0x51, 0, 0, 0) + newFromWrap + oldDekBytes + byteArrayOf(
                (storedVersion shr 24).toByte(), (storedVersion shr 16).toByte(),
                (storedVersion shr 8).toByte(), storedVersion.toByte(),
            ),
        )
        val expected =
            "{\"old_auth_verifier\":\"" + base64Of(FAKE_VERIFIER_BYTES) + "\"," +
                "\"new_salt\":\"" + base64Of(FAKE_SALT_BYTES) + "\"," +
                "\"new_kdf_params\":{\"memory_kib\":" + AccountRules.MEMORY_KIB +
                ",\"iterations\":" + AccountRules.ITERATIONS +
                ",\"parallelism\":" + AccountRules.PARALLELISM + "}," +
                "\"new_kdf_version\":" + AccountRules.KDF_VERSION + "," +
                "\"new_auth_verifier\":\"" + base64Of(FAKE_VERIFIER_BYTES) + "\"," +
                "\"new_wrapped_dek\":\"" + base64Of(keyWrappedDek()) + "\"," +
                "\"new_wrapped_box_privkey\":\"" + base64Of(keyWrappedBox()) + "\"," +
                "\"new_box_pubkey\":\"" + base64Of(keyPublic()) + "\"," +
                "\"new_key_version\":2," +
                "\"prev_wrapped_dek\":\"" + expectedPrev + "\"}"
        assertEquals(expected, bodyText(changeRequest(rig, before)))
    }

    @Test
    fun `the old verifier comes from the old password and the new one from the new password`() {
        val rig = signedIn()
        assertEquals(1, rig.derive.calls.size)
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        change(rig)
        assertEquals(3, rig.derive.calls.size)
        assertEquals(OLD_TEXT, rig.derive.calls[1].password)
        assertEquals(NEW_TEXT, rig.derive.calls[2].password)
        assertArrayEquals(FAKE_SALT_BYTES, rig.derive.calls[1].salt)
        assertEquals(KdfParams(65536, 3, 1, AccountRules.OUTPUT_LENGTH, 1), rig.derive.calls[1].params)
        assertEquals(
            KdfParams(
                AccountRules.MEMORY_KIB, AccountRules.ITERATIONS, AccountRules.PARALLELISM,
                AccountRules.OUTPUT_LENGTH, AccountRules.KDF_VERSION,
            ),
            rig.derive.calls[2].params,
        )
    }

    @Test
    fun `the new keys are stored under the new version and the previous data key is held`() {
        val rig = signedIn()
        val oldDek = rig.credentials.readKeys()!!.keys.dek.bytes.copyOf()
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        change(rig)
        assertKeysStored(rig, 2)
        assertTrue(rig.credentials.previousSlots.last() is PreviousKeySlot.Set)
        assertEquals(1, rig.credentials.previousVersionHeld)
        assertArrayEquals(oldDek, rig.credentials.previousDekCopy())
    }

    @Test
    fun `every derivation of a successful change is wiped`() {
        val rig = signedIn()
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        change(rig)
        assertWiped(rig.derive)
    }

    @Test
    fun `a refusal leaves the session and the stored keys as they were`() {
        val rig = signedIn()
        val recordBefore = rig.sessions.load()
        val savesBefore = rig.log.count { it == "session.save" }
        rig.answerSaltOk()
        rig.http.answer(401, "")
        val failure = assertThrows(AuthFailure::class.java) { change(rig) }
        assertEquals(AuthFailureReason.BAD_CREDENTIALS, failure.reason)
        assertEquals(recordBefore, rig.sessions.load())
        assertEquals(savesBefore, rig.log.count { it == "session.save" })
        assertKeysStored(rig, 1)
    }

    @Test
    fun `a refused change is the fixed refusal`() {
        val rig = signedIn()
        rig.answerSaltOk()
        rig.http.answer(409, "")
        val failure = assertThrows(AuthFailure::class.java) { change(rig) }
        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, failure.reason)
        assertKeysStored(rig, 1)
    }

    @Test
    fun `the states the phone cannot cause are server errors`() {
        val rig = signedIn()
        for (status in listOf(400, 403, 413)) {
            rig.answerSaltOk()
            rig.http.answer(status, "")
            val failure = assertThrows(AuthFailure::class.java) { change(rig) }
            assertEquals(AuthFailureReason.SERVER_ERROR, failure.reason)
        }
        assertKeysStored(rig, 1)
    }

    @Test
    fun `a locked name and a rate limit map like the other calls`() {
        val rig = signedIn()
        rig.answerSaltOk()
        rig.http.answer(423, "")
        assertEquals(
            AuthFailureReason.NAME_LOCKED,
            assertThrows(AuthFailure::class.java) { change(rig) }.reason,
        )
        rig.answerSaltOk()
        rig.http.answer(429, "", listOf("Retry-After" to "45"))
        val limited = assertThrows(AuthFailure::class.java) { change(rig) }
        assertEquals(AuthFailureReason.RATE_LIMITED, limited.reason)
        assertEquals(45, limited.retryAfterSeconds)
    }

    @Test
    fun `no record an undecodable record or another address sends nothing`() {
        val empty = KeyRig()
        assertNull(change(empty))
        assertEquals(0, empty.http.requests.size)

        val garbage = KeyRig()
        garbage.sessions.save("not a record")
        assertNull(change(garbage))
        assertEquals(0, garbage.http.requests.size)

        val elsewhere = KeyRig()
        elsewhere.sessions.save(ADA_RECORD.replace(BASE_URL, "https://else.example"))
        assertNull(change(elsewhere))
        assertEquals(0, elsewhere.http.requests.size)
    }

    @Test
    fun `no stored keys or no key ports refuse before any request`() {
        val keyless = KeyRig()
        keyless.sessions.save(ADA_RECORD)
        val noKeys = assertThrows(AuthFailure::class.java) { change(keyless) }
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, noKeys.reason)
        assertEquals(0, keyless.http.requests.size)

        val rig = signedIn()
        val before = rig.http.requests.size
        val noPorts = assertThrows(AuthFailure::class.java) {
            rig.service(withPorts = false).changePassword(OLD_TEXT.toCharArray(), NEW_TEXT.toCharArray())
        }
        assertEquals(AuthFailureReason.KEYS_UNREADABLE, noPorts.reason)
        assertEquals(before, rig.http.requests.size)
    }

    @Test
    fun `a refused key operation sends nothing`() {
        val rig = signedIn()
        rig.accountKeys.failOn = "wrapDek"
        rig.answerSaltOk()
        val failure = assertThrows(AuthFailure::class.java) { change(rig) }
        assertEquals(AuthFailureReason.KEY_UPLOAD_REFUSED, failure.reason)
        assertEquals(listOf(SALT_URL), rig.urls().drop(3))
        assertKeysStored(rig, 1)
    }

    @Test
    fun `an unreachable server and a failed store are distinct failures`() {
        val down = signedIn()
        down.answerSaltOk()
        down.http.failWith(IOException("down"))
        val unreachable = assertThrows(AuthFailure::class.java) { change(down) }
        assertEquals(AuthFailureReason.SERVER_UNREACHABLE, unreachable.reason)

        val rig = signedIn()
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        rig.credentials.saveFailure = RuntimeException("disk full")
        val stored = assertThrows(AuthFailure::class.java) { change(rig) }
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, stored.reason)
        assertKeysStored(rig, 1)
    }

    @Test
    fun `a derivation refusal passes through`() {
        val rig = signedIn()
        rig.derive.refusal = KdfRefused(KdfRefusal.MEMORY_BELOW_FLOOR)
        rig.answerSaltOk()
        assertThrows(KdfRefused::class.java) { change(rig) }
    }

    @Test
    fun `both password arrays are wiped after the call, on every path`() {
        val rig = signedIn()
        rig.answerSaltOk()
        rig.http.answer(200, keysReplyBody(2))
        val old = OLD_TEXT.toCharArray()
        val fresh = NEW_TEXT.toCharArray()
        rig.service().changePassword(old, fresh)
        assertTrue("the old password array was not wiped", old.all { it == '\u0000' })
        assertTrue("the new password array was not wiped", fresh.all { it == '\u0000' })

        rig.answerSaltOk()
        rig.http.answer(401, "")
        val oldRefused = OLD_TEXT.toCharArray()
        val freshRefused = NEW_TEXT.toCharArray()
        assertThrows(AuthFailure::class.java) {
            rig.service().changePassword(oldRefused, freshRefused)
        }
        assertTrue("the refused old password array was not wiped", oldRefused.all { it == '\u0000' })
        assertTrue("the refused new password array was not wiped", freshRefused.all { it == '\u0000' })
    }
}

private fun KeyRig.answerSaltOk() {
    http.answer(200, saltReplyBody())
}
