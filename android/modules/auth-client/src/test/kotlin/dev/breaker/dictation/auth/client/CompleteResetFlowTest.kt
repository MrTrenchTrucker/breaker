package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.KdfParams
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val COMPLETE_RESET_URL = "https://box.example/v1/auth/complete-reset"
private const val RESET_CODE_TEXT = "reset-ada-123"

/** The complete-reset call: what it sends, what it stores, and every refusal. */
class CompleteResetFlowTest {
    private fun completeReset(rig: Rig): AuthSession =
        rig.service().completeReset("ada", RESET_CODE_TEXT.toCharArray(), TEST_PHRASE_TEXT.toCharArray())

    private fun resetRequest(rig: Rig): AuthHttpRequest =
        rig.http.requests.last { it.url == COMPLETE_RESET_URL }

    @Test
    fun `the call sends one request with no bearer and stores the session`() {
        val rig = Rig()
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        val session = completeReset(rig)
        assertEquals("tok-9", session.token)
        assertEquals(listOf(COMPLETE_RESET_URL), rig.http.requests.map { it.url })
        val sent = resetRequest(rig)
        assertEquals("POST", sent.method)
        assertEquals(listOf("Content-Type" to "application/json"), sent.headers)
        assertNull("a bearer was sent", headerValue(sent, "Authorization"))
        assertTrue("the session was not stored", rig.vault.load()?.contains("tok-9") == true)
    }

    @Test
    fun `the body holds the six named members and no secret outside them`() {
        val rig = Rig()
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        completeReset(rig)
        val sentText = bodyText(resetRequest(rig))
        val expected =
            "{\"username\":\"ada\",\"reset_code\":\"" + RESET_CODE_TEXT + "\",\"salt\":\"" +
                base64Of(FAKE_SALT_BYTES) + "\",\"kdf_params\":{\"memory_kib\":" + AccountRules.MEMORY_KIB +
                ",\"iterations\":" + AccountRules.ITERATIONS +
                ",\"parallelism\":" + AccountRules.PARALLELISM + "}," +
                "\"kdf_version\":" + AccountRules.KDF_VERSION + "," +
                "\"auth_verifier\":\"" + base64Of(FAKE_VERIFIER_BYTES) + "\"}"
        assertEquals(expected, sentText)
        assertEquals("the code appears outside its member", 1, sentText.split(RESET_CODE_TEXT).size - 1)
        assertTrue("the password text leaked into the body", !sentText.contains(TEST_PHRASE_TEXT))
    }

    @Test
    fun `the new password is derived once against the fresh salt`() {
        val rig = Rig()
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        completeReset(rig)
        assertEquals(1, rig.keys.calls.size)
        assertEquals(TEST_PHRASE_TEXT, rig.keys.calls[0].password)
        assertArrayEquals(FAKE_SALT_BYTES, rig.keys.calls[0].salt)
        assertEquals(
            KdfParams(
                AccountRules.MEMORY_KIB, AccountRules.ITERATIONS, AccountRules.PARALLELISM,
                AccountRules.OUTPUT_LENGTH, AccountRules.KDF_VERSION,
            ),
            rig.keys.calls[0].params,
        )
        assertWiped(rig.keys)
    }

    @Test
    fun `the one fixed refusal stores nothing`() {
        val rig = Rig()
        rig.http.answer(401, "")
        val failure = assertThrows(AuthFailure::class.java) { completeReset(rig) }
        assertEquals(AuthFailureReason.COMPLETE_RESET_REFUSED, failure.reason)
        assertNull("a session was stored on a refusal", rig.vault.load())
    }

    @Test
    fun `the states the phone cannot cause are server errors`() {
        for (status in listOf(400, 403, 413)) {
            val rig = Rig()
            rig.http.answer(status, "")
            val failure = assertThrows(AuthFailure::class.java) { completeReset(rig) }
            assertEquals(AuthFailureReason.SERVER_ERROR, failure.reason)
            assertNull("a session was stored on a refusal", rig.vault.load())
        }
    }

    @Test
    fun `a rate limit carries the server's wait`() {
        val rig = Rig()
        rig.http.answer(429, "", listOf("Retry-After" to "45"))
        val limited = assertThrows(AuthFailure::class.java) { completeReset(rig) }
        assertEquals(AuthFailureReason.RATE_LIMITED, limited.reason)
        assertEquals(45, limited.retryAfterSeconds)
    }

    @Test
    fun `an unreadable or wrong-shaped 200 body is an unreadable reply`() {
        for (body in listOf("not json", "{}", "[]")) {
            val rig = Rig()
            rig.http.answer(200, body)
            val failure = assertThrows(AuthFailure::class.java) { completeReset(rig) }
            assertEquals(AuthFailureReason.UNREADABLE_REPLY, failure.reason)
        }
    }

    @Test
    fun `an unreachable server is its own failure`() {
        val rig = Rig()
        rig.http.failWith(IOException("down"))
        val failure = assertThrows(AuthFailure::class.java) { completeReset(rig) }
        assertEquals(AuthFailureReason.SERVER_UNREACHABLE, failure.reason)
    }

    @Test
    fun `a weak password or a bad username is refused before any request`() {
        val weak = Rig()
        val weakFailure = assertThrows(AuthFailure::class.java) {
            weak.service().completeReset("ada", RESET_CODE_TEXT.toCharArray(), "short".toCharArray())
        }
        assertEquals(AuthFailureReason.WEAK_PASSWORD, weakFailure.reason)
        assertEquals(0, weak.http.requests.size)

        val badName = Rig()
        val nameFailure = assertThrows(AuthFailure::class.java) {
            badName.service().completeReset("!!", RESET_CODE_TEXT.toCharArray(), TEST_PHRASE_TEXT.toCharArray())
        }
        assertEquals(AuthFailureReason.BAD_USERNAME, nameFailure.reason)
        assertEquals(0, badName.http.requests.size)
    }

    @Test
    fun `both the code and the password arrays are wiped on every path`() {
        val rig = Rig()
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        val code = RESET_CODE_TEXT.toCharArray()
        val pw = TEST_PHRASE_TEXT.toCharArray()
        rig.service().completeReset("ada", code, pw)
        assertTrue("the code array was not wiped", code.all { it.code == 0 })
        assertTrue("the password array was not wiped", pw.all { it.code == 0 })

        val refused = Rig()
        refused.http.answer(401, "")
        val codeRefused = RESET_CODE_TEXT.toCharArray()
        val pwRefused = TEST_PHRASE_TEXT.toCharArray()
        assertThrows(AuthFailure::class.java) {
            refused.service().completeReset("ada", codeRefused, pwRefused)
        }
        assertTrue("the refused code array was not wiped", codeRefused.all { it.code == 0 })
        assertTrue("the refused password array was not wiped", pwRefused.all { it.code == 0 })
    }
}
