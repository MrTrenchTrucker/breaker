package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.RateLimitResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule of [enforceFailureCap] played through its ports: peek, then count. It fails CLOSED (ADR-041 Update
 * "fail closed", proposed): a failed switch read counts as on, and a failed peek or count is [LimitBlock.StoreDown].
 */
internal class RateLimitFailureCapPortsTest {

    private val refusal = RateLimitResult.Refused(30)
    private val peeked = ArrayList<String>()
    private val counted = ArrayList<String>()

    private fun enforce(
        switchOn: suspend () -> Boolean = { true },
        peekOver: suspend (String) -> RateLimitResult.Refused? = { null },
        countFailure: suspend (String) -> Unit = { },
    ): LimitBlock? = runBlocking {
        enforceFailureCap(
            switchOn,
            { "203.0.113.5" },
            { address -> peeked.add(address); peekOver(address) },
            { address -> countFailure(address); counted.add(address) },
        )
    }

    private fun outcome(block: suspend () -> LimitBlock?): String = runBlocking {
        try {
            block()
            "returned"
        } catch (stopped: CancellationException) {
            "cancelled"
        }
    }

    @Test
    fun `under the cap the failure is counted once for the address and the request goes on`() {
        assertNull("sync-api: no refusal", enforce())
        assertEquals("sync-api: peeked with the address", listOf("203.0.113.5"), peeked)
        assertEquals("sync-api: counted once for the address", listOf("203.0.113.5"), counted)
    }

    @Test
    fun `over the cap the refusal comes back and nothing is counted`() {
        val over = enforce(peekOver = { refusal })
        assertTrue("sync-api: over the cap: $over", over is LimitBlock.Over)
        assertSame("sync-api: the refusal itself", refusal, (over as LimitBlock.Over).refused)
        assertEquals("sync-api: nothing counted", 0, counted.size)
    }

    @Test
    fun `a switch that is off peeks nothing and counts nothing`() {
        assertNull("sync-api: off is no limit", enforce(switchOn = { false }, peekOver = { refusal }))
        assertEquals("sync-api: no peek", 0, peeked.size)
        assertEquals("sync-api: no count", 0, counted.size)
    }

    @Test
    fun `a switch read that fails counts as on and the cap is peeked and the failure counted`() {
        val result = enforce(switchOn = { throw IllegalStateException("switch store down") })
        assertNull("sync-api: under the cap the request goes on", result)
        assertEquals("sync-api: peeked once", 1, peeked.size)
        assertEquals("sync-api: counted once", 1, counted.size)
    }

    @Test
    fun `a failing cap check is store down and nothing is counted`() {
        assertSame("sync-api: store down", LimitBlock.StoreDown, enforce(peekOver = { throw IllegalStateException("counter down") }))
        assertEquals("sync-api: nothing counted", 0, counted.size)
    }

    @Test
    fun `a failing count is store down`() {
        assertSame("sync-api: store down", LimitBlock.StoreDown, enforce(countFailure = { throw IllegalStateException("counter down") }))
    }

    @Test
    fun `an address port that fails is store down and nothing is peeked or counted`() {
        val result = runBlocking {
            enforceFailureCap({ true }, { throw IllegalStateException("no address") }, { peeked.add(it); null }, { counted.add(it) })
        }
        assertSame("sync-api: store down", LimitBlock.StoreDown, result)
        assertEquals("sync-api: no peek", 0, peeked.size)
        assertEquals("sync-api: no count", 0, counted.size)
    }

    @Test
    fun `a cancellation from the switch read propagates`() {
        assertEquals("cancelled", outcome { enforceFailureCap({ throw CancellationException("stop") }, { "a" }, { null }, { }) })
    }

    @Test
    fun `a cancellation from the cap check propagates`() {
        assertEquals("cancelled", outcome { enforceFailureCap({ true }, { "a" }, { throw CancellationException("stop") }, { }) })
    }

    @Test
    fun `a cancellation from the count propagates`() {
        assertEquals("cancelled", outcome { enforceFailureCap({ true }, { "a" }, { null }, { throw CancellationException("stop") }) })
    }
}
