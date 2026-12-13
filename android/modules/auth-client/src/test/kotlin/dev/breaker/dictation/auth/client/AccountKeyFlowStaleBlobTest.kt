package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.PreviousKeyState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flow-level tests for stale/mismatched previous-DEK blobs using the fake account keys. */
class AccountKeyFlowStaleBlobTest {

    private val kr = KeyRig()
    private val service = kr.service()

    private fun queueKeyed(body: String) {
        kr.rig.answerSaltOk()
        kr.http.answer(200, body)
    }

    /** A blob made for slot version 1, served at key version 3 (slot 2), is unreadable and the stored slot is kept. */
    @Test
    fun `prevWrappedDek made for version 1 served with keyVersion 3 is UNREADABLE and slot kept`() {
        val blob = kr.accountKeys.wrapPreviousDek(
            DataEncryptionKey(keyPattern(32, 0x44)),
            DataEncryptionKey(keyPattern(32, 0xA0)),
            1,
        )
        val body = loginReplyWithKeysBody(
            "tok-k",
            keyWrappedDek(),
            keyWrappedBox(),
            keyPublic(),
            3,
            ",\"prev_wrapped_dek\":\"" + base64Of(blob.bytes.copyOf()) + "\"",
        )
        queueKeyed(body)
        val session = service.login("ada", testPassword())

        assertEquals("login completes", "tok-k", session.token)
        assertEquals("slot kept", PreviousKeySlot.Keep, kr.credentials.previousSlots.last())
        assertEquals("state UNREADABLE", PreviousKeyState.UNREADABLE, service.lastPreviousKey)
    }

    /** A blob made for slot version 2, served at key version 3 (slot 2), is stored as slot 2. */
    @Test
    fun `prevWrappedDek made for version 2 served with keyVersion 3 is STORED with slot 2`() {
        val blob = kr.accountKeys.wrapPreviousDek(
            DataEncryptionKey(keyPattern(32, 0x44)),
            DataEncryptionKey(keyPattern(32, 0xA0)),
            2,
        )
        val body = loginReplyWithKeysBody(
            "tok-k",
            keyWrappedDek(),
            keyWrappedBox(),
            keyPublic(),
            3,
            ",\"prev_wrapped_dek\":\"" + base64Of(blob.bytes.copyOf()) + "\"",
        )
        queueKeyed(body)
        val session = service.login("ada", testPassword())

        assertEquals("login completes", "tok-k", session.token)
        val slot = kr.credentials.previousSlots.single()
        assertTrue("slot is Set", slot is PreviousKeySlot.Set)
        val setSlot = slot as PreviousKeySlot.Set
        assertEquals("version 2 stored", 2, setSlot.version)
        assertEquals("state STORED", PreviousKeyState.STORED, service.lastPreviousKey)
        kr.credentials.previousDekCopy()?.let { assertArrayEquals(keyPattern(32, 0x44), it) }
    }

    /** A blob made for slot version 3, served at key version 3 (slot 2), is unreadable and the stored slot is kept. */
    @Test
    fun `prevWrappedDek made for version 3 served with keyVersion 3 is UNREADABLE and slot kept`() {
        val blob = kr.accountKeys.wrapPreviousDek(
            DataEncryptionKey(keyPattern(32, 0x44)),
            DataEncryptionKey(keyPattern(32, 0xA0)),
            3,
        )
        val body = loginReplyWithKeysBody(
            "tok-k",
            keyWrappedDek(),
            keyWrappedBox(),
            keyPublic(),
            3,
            ",\"prev_wrapped_dek\":\"" + base64Of(blob.bytes.copyOf()) + "\"",
        )
        queueKeyed(body)
        val session = service.login("ada", testPassword())

        assertEquals("login completes", "tok-k", session.token)
        assertEquals("slot kept", PreviousKeySlot.Keep, kr.credentials.previousSlots.last())
        assertEquals("state UNREADABLE", PreviousKeyState.UNREADABLE, service.lastPreviousKey)
    }
}