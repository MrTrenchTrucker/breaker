package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.KdfRefused
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The password-change request encoder: the ten members, their fixed order and their wire forms. */
class ChangePasswordWireTest {
    private val salt = ByteArray(16) { 1 }
    private val wrapped = ByteArray(60) { 2 }
    private val public = ByteArray(32) { 3 }

    private fun encode(kdfVersion: Int = AccountRules.KDF_VERSION): ByteArray =
        RequestEncoder.encodeChangePassword(
            "T0xkVmVy", salt, AccountRules.MEMORY_KIB, AccountRules.ITERATIONS,
            AccountRules.PARALLELISM, kdfVersion, "TmV3VmVy", wrapped, wrapped, public, 7, wrapped,
        )

    @Test
    fun `the body holds the ten members in the server's fixed order`() {
        assertEquals(
            "{\"old_auth_verifier\":\"T0xkVmVy\"," +
                "\"new_salt\":\"" + base64Of(salt) + "\"," +
                "\"new_kdf_params\":{\"memory_kib\":" + AccountRules.MEMORY_KIB +
                ",\"iterations\":" + AccountRules.ITERATIONS +
                ",\"parallelism\":" + AccountRules.PARALLELISM + "}," +
                "\"new_kdf_version\":" + AccountRules.KDF_VERSION + "," +
                "\"new_auth_verifier\":\"TmV3VmVy\"," +
                "\"new_wrapped_dek\":\"" + base64Of(wrapped) + "\"," +
                "\"new_wrapped_box_privkey\":\"" + base64Of(wrapped) + "\"," +
                "\"new_box_pubkey\":\"" + base64Of(public) + "\"," +
                "\"new_key_version\":7," +
                "\"prev_wrapped_dek\":\"" + base64Of(wrapped) + "\"}",
            String(encode(), Charsets.UTF_8),
        )
    }

    @Test
    fun `a kdf version other than one is refused before any wire byte`() {
        assertThrows(KdfRefused::class.java) { encode(kdfVersion = 2) }
    }
}
