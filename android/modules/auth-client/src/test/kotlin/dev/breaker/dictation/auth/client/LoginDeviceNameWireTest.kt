package dev.breaker.dictation.auth.client

import dev.breaker.shared.api.LoginRequest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The sign-in body with and without the device name: the plain bytes, the last member and the escaping. */
class LoginDeviceNameWireTest {
    private val verifier = base64Of(FAKE_VERIFIER_BYTES)

    private fun bodyOf(name: String?): String =
        String(RequestEncoder.encodeLogin(LoginRequest("ada", verifier, name)), Charsets.UTF_8)

    @Test
    fun `a sign-in without a name keeps the bytes the login test pins`() {
        assertEquals("{\"username\":\"ada\",\"auth_verifier\":\"" + verifier + "\"}", bodyOf(null))
    }

    @Test
    fun `the device name is the last member and is escaped by the same helper`() {
        val letter = String(Character.toChars(0xE9))
        val name = "a\"b\\c" + letter
        assertEquals(
            "{\"username\":\"ada\",\"auth_verifier\":\"" + verifier +
                "\",\"device_name\":\"a\\\"b\\\\c" + letter + "\"}",
            bodyOf(name),
        )
    }
}
