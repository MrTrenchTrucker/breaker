package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The stamp of the server attempt and what the phone decode may use of it. A fake clock; no real time. */
internal class ServerWaitHolderTest {

    private var now: Long = 0L
    private val holder = ServerWaitHolder { now }

    @Test
    fun `no stamp gives no cap`() {
        assertNull("before any server attempt there is no cap", holder.remainingMs())
    }

    @Test
    fun `a null wait gives no cap`() {
        holder.begin(null)
        assertNull("a stamp with no wait is no cap", holder.remainingMs())
    }

    @Test
    fun `wait plus the allowance, less the elapsed time`() {
        now = 0L
        holder.begin(10)
        now = 4_000L
        assertEquals("10 s wait plus 60 s allowance, 4 s gone", 66_000L, holder.remainingMs())
    }

    @Test
    fun `the value moves with the clock`() {
        now = 0L
        holder.begin(10)
        now = 9_000L
        assertEquals("a later read gives less time left", 61_000L, holder.remainingMs())
    }

    @Test
    fun `clear makes it null`() {
        now = 0L
        holder.begin(10)
        holder.clear()
        assertNull("a cleared stamp is no cap", holder.remainingMs())
    }

    @Test
    fun `exactly the wait plus the allowance gives zero`() {
        now = 0L
        holder.begin(10)
        now = 70_000L
        assertEquals("the edge is zero", 0L, holder.remainingMs())
    }

    @Test
    fun `one millisecond past the end gives minus one, not a default`() {
        now = 0L
        holder.begin(10)
        now = 70_001L
        assertEquals("a negative left is returned as it is", -1L, holder.remainingMs())
    }

    @Test
    fun `a clock that steps backwards counts no elapsed time`() {
        now = 5_000L
        holder.begin(10)
        now = 1_000L
        assertEquals("negative elapsed is clamped to zero", 70_000L, holder.remainingMs())
    }

    @Test
    fun `consume returns the value once and then nothing`() {
        now = 0L
        holder.begin(10)
        now = 4_000L
        assertEquals("the first consume reads the value", 66_000L, holder.consumeRemainingMs())
        assertNull("a second consume finds the stamp already taken", holder.consumeRemainingMs())
    }

    @Test
    fun `a new begin forgets the old end`() {
        now = 0L
        holder.begin(10)
        now = 100_000L
        holder.begin(10)
        assertEquals("the new attempt starts its own clock", 70_000L, holder.remainingMs())
    }
}
