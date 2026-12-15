package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.KdfRefused
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The complete-reset request encoder: the six members, their fixed order and their wire forms. */
class CompleteResetWireTest {
    private val salt = ByteArray(16) { 1 }

    private fun encode(kdfVersion: Int = AccountRules.KDF_VERSION): ByteArray =
        RequestEncoder.encodeCompleteReset(
            "ada", "code-123456", base64Of(salt), AccountRules.MEMORY_KIB, AccountRules.ITERATIONS,
            AccountRules.PARALLELISM, kdfVersion, "TmV3VmVy",
        )

    @Test
    fun `the body holds the six members in the server's fixed order`() {
        assertEquals(
            "{\"username\":\"ada\",\"reset_code\":\"code-123456\",\"salt\":\"" + base64Of(salt) + "\"," +
                "\"kdf_params\":{\"memory_kib\":" + AccountRules.MEMORY_KIB +
                ",\"iterations\":" + AccountRules.ITERATIONS +
                ",\"parallelism\":" + AccountRules.PARALLELISM + "}," +
                "\"kdf_version\":" + AccountRules.KDF_VERSION + "," +
                "\"auth_verifier\":\"TmV3VmVy\"}",
            String(encode(), Charsets.UTF_8),
        )
    }

    @Test
    fun `a kdf version other than one is refused before any wire byte`() {
        assertThrows(KdfRefused::class.java) { encode(kdfVersion = 2) }
    }
}
