package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SignInAttempt
import dev.breaker.dictation.core.model.SignInPrivateKey
import dev.breaker.dictation.core.port.HandoffReceipt
import dev.breaker.dictation.core.port.HandoffReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RekeyFinishingHandoffTest {

    private val code = "Q".repeat(43)

    private fun attempt(): SignInAttempt = SignInAttempt(
        "A".repeat(43).toByteArray(Charsets.US_ASCII),
        SignInPrivateKey(ByteArray(32) { 3 }),
        ByteArray(32) { 1 },
        "D".repeat(43),
    )

    @Test
    fun `a taken receipt runs the finish once and the receipt is returned as it was`() {
        var finishes = 0
        val inner = HandoffReceiver { _, _ -> HandoffReceipt.TAKEN }
        val wrapped = finishingHandoff(inner) { finishes += 1 }

        val receipt = wrapped.onHandoff(code, attempt())

        assertEquals(HandoffReceipt.TAKEN, receipt)
        assertEquals(1, finishes)
    }

    @Test
    fun `a receipt that is not finished does not run the finish and is returned as it was`() {
        var finishes = 0
        val inner = HandoffReceiver { _, _ -> HandoffReceipt.NOT_FINISHED }
        val wrapped = finishingHandoff(inner) { finishes += 1 }

        val receipt = wrapped.onHandoff(code, attempt())

        assertEquals(HandoffReceipt.NOT_FINISHED, receipt)
        assertEquals(0, finishes)
    }

    @Test
    fun `the inner receiver runs before the finish`() {
        val events = mutableListOf<String>()
        val inner = HandoffReceiver { _, _ ->
            events += "receive"
            HandoffReceipt.TAKEN
        }
        val wrapped = finishingHandoff(inner) { events += "finish" }

        wrapped.onHandoff(code, attempt())

        assertEquals(listOf("receive", "finish"), events)
    }

    @Test
    fun `a throw from the inner receiver skips the finish and reaches the caller`() {
        var finishes = 0
        val inner = HandoffReceiver { _, _ -> throw IllegalStateException("refused") }
        val wrapped = finishingHandoff(inner) { finishes += 1 }

        assertThrows(IllegalStateException::class.java) { wrapped.onHandoff(code, attempt()) }

        assertEquals(0, finishes)
    }
}
