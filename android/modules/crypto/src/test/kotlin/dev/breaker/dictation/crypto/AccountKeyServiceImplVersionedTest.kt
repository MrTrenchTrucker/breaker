package dev.breaker.dictation.crypto

import dev.breaker.dictation.core.model.CryptoRefused
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.WrappedPreviousDek
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Versioned AAD contract tests for AccountKeyServiceImpl. */
class AccountKeyServiceImplVersionedTest : CryptoServiceTestFixture() {

    private val newDek = DataEncryptionKey(patterned(0xC0, 32))
    private val previousDek = DataEncryptionKey(patterned(0x20, 32))
    private val service = AccountKeyServiceImpl(CountingUpNonces(0x30)) { size -> ByteArray(size) }

    /** A failure means a blob wrapped for version N does not open with the same version. */
    @Test
    fun `wrap and unwrap with the same version N succeeds`() {
        val wrapped = service.wrapPreviousDek(previousDek, newDek, 1)
        val opened = service.unwrapPreviousDek(wrapped, newDek, 1)
        assertArrayEquals("version 1", previousDek.bytes, opened.bytes)

        val wrapped3 = service.wrapPreviousDek(previousDek, newDek, 3)
        val opened3 = service.unwrapPreviousDek(wrapped3, newDek, 3)
        assertArrayEquals("version 3", previousDek.bytes, opened3.bytes)
    }

    /** A failure means a blob wrapped for version N opens with version N+1. */
    @Test
    fun `unwrap with version N+1 is refused`() {
        val wrapped = service.wrapPreviousDek(previousDek, newDek, 1)
        assertThrows("version 1 blob opened with version 2", CryptoRefused::class.java) {
            service.unwrapPreviousDek(wrapped, newDek, 2)
        }

        val wrapped3 = service.wrapPreviousDek(previousDek, newDek, 3)
        assertThrows("version 3 blob opened with version 4", CryptoRefused::class.java) {
            service.unwrapPreviousDek(wrapped3, newDek, 4)
        }
    }

    /** A failure means a blob wrapped for version N opens with version N-1. */
    @Test
    fun `unwrap with version N-1 is refused`() {
        val wrapped = service.wrapPreviousDek(previousDek, newDek, 2)
        assertThrows("version 2 blob opened with version 1", CryptoRefused::class.java) {
            service.unwrapPreviousDek(wrapped, newDek, 1)
        }

        val wrapped3 = service.wrapPreviousDek(previousDek, newDek, 3)
        assertThrows("version 3 blob opened with version 2", CryptoRefused::class.java) {
            service.unwrapPreviousDek(wrapped3, newDek, 2)
        }
    }

    /** A failure means a blob made with the old constant AAD (PREVIOUS_DEK_AAD_TEXT) is accepted under versioned AAD. */
    @Test
    fun `old constant AAD blob is refused under version 1 and 3`() {
        val oldAad = aadBytes(PREVIOUS_DEK_AAD_TEXT)
        val nonce = patterned(0x70, GCM_NONCE_BYTES)
        val oldBlob = sealKey(previousDek.bytes, newDek.bytes, oldAad, nonce)

        assertThrows("old AAD blob accepted under version 1", CryptoRefused::class.java) {
            service.unwrapPreviousDek(WrappedPreviousDek(oldBlob), newDek, 1)
        }
        assertThrows("old AAD blob accepted under version 3", CryptoRefused::class.java) {
            service.unwrapPreviousDek(WrappedPreviousDek(oldBlob), newDek, 3)
        }
    }
}