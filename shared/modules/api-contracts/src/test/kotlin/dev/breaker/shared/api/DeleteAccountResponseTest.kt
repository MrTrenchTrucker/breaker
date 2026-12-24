package dev.breaker.shared.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DeleteAccountResponseTest {

    @Test
    fun `the two status words of the contract are accepted`() {
        assertEquals("deleted", DeleteAccountResponse("deleted").status)
        assertEquals("finishing", DeleteAccountResponse("finishing").status)
    }

    @Test
    fun `any other status word is refused`() {
        for (word in listOf("", "done", "Deleted", "finishing ")) {
            assertThrows(word, IllegalArgumentException::class.java) { DeleteAccountResponse(word) }
        }
    }
}
