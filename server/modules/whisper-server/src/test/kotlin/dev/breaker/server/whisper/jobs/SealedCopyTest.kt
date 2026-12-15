package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TestDatabases
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class SealedCopyTest {

    private val forward: String = UUID(0x0123_4567_89AB_CDEFL, 0x0FED_CBA9_8765_4321L).toString()
    private val sealed68: String = "Zm9v".repeat(17)
    private val forwardMessage = "whisper-server: the forward id must be a lowercase canonical UUID"
    private val accountMessage = "whisper-server: the account id must be positive"
    private val sealedMessage = "whisper-server: the sealed copy is not valid sealed-box base64"

    @Test
    fun `a valid copy keeps its three fields`() {
        val copy = SealedCopy(forward, 7L, sealed68)
        assertEquals("whisper-server: the forward id", forward, copy.forwardId)
        assertEquals("whisper-server: the account id", 7L, copy.accountId)
        assertEquals("whisper-server: the sealed text", sealed68, copy.sealedB64)
    }

    @Test
    fun `a forward id that is not a lower-case canonical UUID is refused`() {
        val badIds = listOf(
            forward.uppercase(),
            forward.dropLast(1),
            forward + "0",
            forward.replaceRange(8, 9, "0").toString(),
            forward.replaceRange(0, 1, "g").toString(),
        )
        for (bad in badIds) {
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("a bad forward id") {
                SealedCopy(bad, 7L, sealed68)
            }
            assertEquals("whisper-server: the refusal of a bad forward id", forwardMessage, failure.message)
        }
    }

    @Test
    fun `an account id of zero or below is refused`() {
        for (bad in listOf(0L, -1L)) {
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("an account id of $bad") {
                SealedCopy(forward, bad, sealed68)
            }
            assertEquals("whisper-server: the refusal of a bad account id", accountMessage, failure.message)
        }
    }

    @Test
    fun `sealed text that is empty, has the wrong length, or has a bad character is refused`() {
        val badTexts = listOf(
            "",
            "Zm9v".repeat(16),
            "Zm9v".repeat(16) + "Zm9",
            "Zm9v".repeat(18) + "Z",
            "Zm9v".repeat(262124),
            sealed68.replaceRange(0, 1, " ").toString(),
            sealed68.replaceRange(0, 1, "*").toString(),
            sealed68.replaceRange(10, 11, "=").toString(),
        )
        for (bad in badTexts) {
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("a bad sealed text") {
                SealedCopy(forward, 7L, bad)
            }
            assertEquals("whisper-server: the refusal of a bad sealed text", sealedMessage, failure.message)
        }
    }

    @Test
    fun `sealed text at the smallest and largest accepted lengths is kept`() {
        val smallest = SealedCopy(forward, 7L, sealed68)
        assertEquals("whisper-server: the smallest accepted length", 68, smallest.sealedB64.length)
        val largest = SealedCopy(forward, 7L, "Zm9v".repeat(262123))
        assertEquals("whisper-server: the largest accepted length", 1_048_492, largest.sealedB64.length)
    }

    @Test
    fun `sealed text with padding at its end is accepted`() {
        val padded = SealedCopy(forward, 7L, "Zm9v".repeat(16) + "YQ==")
        assertEquals("whisper-server: padded sealed text length", 68, padded.sealedB64.length)
    }

    @Test
    fun `the refusal message of a bad sealed text never contains the text`() {
        val text = "Zm9v".repeat(16) + "Zm9-"
        val failure = TestDatabases.expectFailure<IllegalArgumentException>("a sealed text with a hyphen") {
            SealedCopy(forward, 7L, text)
        }
        assertFalse("whisper-server: the refusal message must not carry the sealed text", failure.message.orEmpty().contains(text))
    }

    @Test
    fun `toString names the forward id and the account id and never the sealed text`() {
        val text = SealedCopy(forward, 7L, sealed68).toString()
        assertTrue("whisper-server: toString must name the forward id", text.contains(forward))
        assertTrue("whisper-server: toString must name the account id", text.contains("accountId=7"))
        assertFalse("whisper-server: toString must not carry the sealed text", text.contains(sealed68))
    }
}
