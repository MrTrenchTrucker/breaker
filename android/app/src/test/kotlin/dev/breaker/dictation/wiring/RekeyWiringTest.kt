package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.CipherText
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.EncryptedText
import dev.breaker.dictation.core.model.KeyEncryptionKey
import dev.breaker.dictation.core.model.SealedSignInPackage
import dev.breaker.dictation.core.model.SignInPrivateKey
import dev.breaker.dictation.core.model.WrappedDek
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.sync.RekeyPassCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RekeyWiringTest {

    private val previousKey = DataEncryptionKey(ByteArray(32) { 3 })
    private val currentKeys = AccountKeys(DataEncryptionKey(ByteArray(32) { 4 }), BoxPrivateKey(ByteArray(32) { 5 }))

    private var made = 0
    private val fakeCrypto = RekeyFakeCrypto()

    private fun wiring(): RekeyWiring =
        RekeyWiring({ made++; fakeCrypto }) { error("the auth service is not used by these tests") }

    @Test
    fun `the converter answers false while the pass is the default`() {
        val converter = wiring().converter

        assertFalse(converter.convertPending(previousKey, currentKeys))
    }

    @Test
    fun `the converter reads the pass at call time so a pass set later is used`() {
        val rekey = wiring()
        val converter = rekey.converter
        assertFalse(converter.convertPending(previousKey, currentKeys))

        rekey.pass = { RekeyPassCounts(converted = 1, left = 0) }

        assertTrue(converter.convertPending(previousKey, currentKeys))
    }

    @Test
    fun `the crypto factory is not called at construction`() {
        wiring()

        assertEquals(0, made)
    }

    @Test
    fun `crypto read three times builds once and is the same object each time`() {
        val rekey = wiring()

        val first = rekey.crypto
        val second = rekey.crypto
        val third = rekey.crypto

        assertEquals(1, made)
        assertSame(fakeCrypto, first)
        assertSame(first, second)
        assertSame(first, third)
    }

    private class RekeyFakeCrypto : CryptoService {
        override fun openSignInPackage(
            sealedPackage: SealedSignInPackage,
            signInPrivateKey: SignInPrivateKey,
        ): AccountKeys = throw UnsupportedOperationException("not used")

        override fun unwrapDek(wrappedDek: WrappedDek, kek: KeyEncryptionKey): DataEncryptionKey =
            throw UnsupportedOperationException("not used")

        override fun encrypt(plaintext: String, dek: DataEncryptionKey, aad: ByteArray): CipherText =
            throw UnsupportedOperationException("not used")

        override fun decrypt(cipherText: CipherText, dek: DataEncryptionKey, aad: ByteArray): String =
            throw UnsupportedOperationException("not used")

        override fun toEncryptedText(cipherText: CipherText): EncryptedText =
            throw UnsupportedOperationException("not used")
    }
}
