package dev.breaker.dictation.auth.client

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

private const val RESET_URL = "https://box.example/v1/auth/complete-reset"

/** The optional device name of the complete-reset request: where it stands, when it is left out, and the one retry. */
class CompleteResetDeviceNameTest {
    private val nameText = "handset-ZQ7"

    /** The request text of the call on the rig's fakes, up to the end of its six required members. */
    private val sixMembers =
        "{\"username\":\"ada\",\"reset_code\":\"reset-ada-123\",\"salt\":\"" + base64Of(FAKE_SALT_BYTES) +
            "\",\"kdf_params\":{\"memory_kib\":" + AccountRules.MEMORY_KIB +
            ",\"iterations\":" + AccountRules.ITERATIONS + ",\"parallelism\":" + AccountRules.PARALLELISM +
            "},\"kdf_version\":" + AccountRules.KDF_VERSION +
            ",\"auth_verifier\":\"" + base64Of(FAKE_VERIFIER_BYTES) + "\""

    private val namedReset = "$sixMembers,\"device_name\":\"$nameText\"}"
    private val badRequest = "{\"error\":\"bad_request\",\"message\":\"Invalid request body\"}"

    private fun complete(rig: Rig, ports: AccountKeyPorts? = null, name: () -> String?) =
        ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            keyPorts = ports,
            saltSource = { rig.salt },
            deviceName = name,
        ).completeReset("ada", "reset-ada-123".toCharArray(), testPassword())

    private fun encode(name: String?): ByteArray =
        RequestEncoder.encodeCompleteReset(
            "ada", "reset-ada-123", base64Of(FAKE_SALT_BYTES), AccountRules.MEMORY_KIB, AccountRules.ITERATIONS,
            AccountRules.PARALLELISM, AccountRules.KDF_VERSION, base64Of(FAKE_VERIFIER_BYTES), name,
        )

    @Test
    fun `the name is read once and sent last in the reset request`() {
        val rig = Rig()
        var reads = 0
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        val session = complete(rig) {
            reads += 1
            nameText
        }
        assertEquals("tok-9", session.token)
        assertEquals(listOf(RESET_URL), rig.http.requests.map { it.url })
        assertEquals(namedReset, bodyText(rig.http.requests[0]))
        assertEquals("the name is read once for the call", 1, reads)
    }

    @Test
    fun `a name the phone's rule refuses, a failing provider and no name leave the request at its six members`() {
        val providers: List<() -> String?> = listOf(
            { null },
            { throw IllegalStateException("the provider refused") },
            { "   " },
            { "a".repeat(65) },
            { "ab\u0007c" },
            { "Pixel\uD800" },
        )
        for ((index, provider) in providers.withIndex()) {
            val rig = Rig()
            rig.http.answer(200, loginReplyBody("tok-9", "user"))
            complete(rig, name = provider)
            assertEquals("provider $index", "$sixMembers}", bodyText(rig.http.requests.single()))
        }
    }

    @Test
    fun `a 400 bad_request to a reset with the name is retried once without it and the reset succeeds`() {
        val rig = Rig()
        var reads = 0
        rig.http.answer(400, badRequest)
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        val session = complete(rig) {
            reads += 1
            nameText
        }
        assertEquals("tok-9", session.token)
        assertEquals(listOf(RESET_URL, RESET_URL), rig.http.requests.map { it.url })
        assertEquals(listOf(namedReset, "$sixMembers}"), rig.http.requests.map { bodyText(it) })
        assertEquals("one key derivation", 1, rig.keys.calls.size)
        assertEquals("the name is read once for the call", 1, reads)
    }

    @Test
    fun `a 401 and every other status is never retried even with the bad_request body`() {
        val expected = listOf(
            401 to AuthFailureReason.COMPLETE_RESET_REFUSED,
            403 to AuthFailureReason.SERVER_ERROR,
            413 to AuthFailureReason.SERVER_ERROR,
            429 to AuthFailureReason.RATE_LIMITED,
            503 to AuthFailureReason.SERVER_ERROR,
        )
        for ((status, reason) in expected) {
            val rig = Rig()
            rig.http.answer(status, badRequest)
            rig.http.answer(200, loginReplyBody("tok-9", "user"))
            val failure = assertThrows(AuthFailure::class.java) { complete(rig) { nameText } }
            assertEquals("status $status", reason, failure.reason)
            assertEquals("status $status", listOf(namedReset), rig.http.requests.map { bodyText(it) })
        }
    }

    @Test
    fun `a second 400 is a refusal, is not retried again and stores nothing`() {
        val rig = Rig()
        rig.http.answer(400, badRequest)
        rig.http.answer(400, badRequest)
        rig.http.answer(200, loginReplyBody("tok-9", "user"))
        val failure = assertThrows(AuthFailure::class.java) { complete(rig) { nameText } }
        assertEquals(AuthFailureReason.SERVER_ERROR, failure.reason)
        assertEquals(listOf(namedReset, "$sixMembers}"), rig.http.requests.map { bodyText(it) })
        assertNull("the refused reset stored a session", rig.vault.load())
        assertFalse(failure.toString().contains(nameText))
    }

    @Test
    fun `a 400 is not retried for a request without a name or for a body that is not bad_request`() {
        val cases = listOf<Pair<String?, String>>(
            null to badRequest,
            nameText to "",
            nameText to "not json",
            nameText to "{\"error\":\"unauthorized\"}",
        )
        for ((index, case) in cases.withIndex()) {
            val rig = Rig()
            rig.http.answer(400, case.second)
            rig.http.answer(200, loginReplyBody("tok-9", "user"))
            val failure = assertThrows(AuthFailure::class.java) { complete(rig) { case.first } }
            assertEquals("case $index", AuthFailureReason.SERVER_ERROR, failure.reason)
            assertEquals("case $index", listOf(RESET_URL), rig.http.requests.map { it.url })
        }
    }

    @Test
    fun `after a retried reset the key step's sign-in goes without the name and is sent once`() {
        val kr = KeyRig()
        kr.http.answer(400, badRequest)
        kr.http.answer(200, loginReplyBody("tok-9", "user"))
        kr.http.answer(409)
        kr.http.answer(200, keyedLoginBody("tok-10", 3))
        kr.http.answer(200)
        val session = complete(kr.rig, kr.ports) { nameText }
        assertEquals("tok-10", session.token)
        assertEquals(listOf(RESET_URL, RESET_URL, KEY_KEYS_URL, LOGIN_URL, LOGOUT_URL), kr.http.requests.map { it.url })
        assertEquals(
            "{\"username\":\"ada\",\"auth_verifier\":\"" + base64Of(FAKE_VERIFIER_BYTES) + "\"}",
            bodyText(kr.http.requests.single { it.url == LOGIN_URL }),
        )
    }

    @Test
    fun `the encoder escapes the name and writes no member for a null name`() {
        assertArrayEquals("$sixMembers}".toByteArray(), encode(null))
        assertEquals(
            "$sixMembers,\"device_name\":\"My \\\"best\\\" phone\"}",
            String(encode("My \"best\" phone"), Charsets.UTF_8),
        )
    }
}
