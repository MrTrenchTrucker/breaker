package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

internal class StampingServerEngineTest {

    private var now: Long = 0L
    private val holder = ServerWaitHolder { now }
    private val request = SttRequest(FloatArray(4), byteArrayOf(1), "small", "en")

    /** An engine that returns one result, or throws, and counts its calls. */
    private class Inner(var result: SttResult?, var error: RuntimeException? = null) : SttEngine {
        var calls = 0
        override fun transcribe(request: SttRequest): SttResult {
            calls++
            error?.let { throw it }
            return checkNotNull(result)
        }
    }

    @Test
    fun `a success clears the stamp`() {
        now = 0L
        val success = SttResult.Success("from the server")
        val engine = StampingServerEngine(Inner(success), holder) { 10 }
        val result = engine.transcribe(request)
        assertSame("the result passes through unchanged", success, result)
        assertNull("a server success clears the cap", holder.remainingMs())
    }

    @Test
    fun `a failure keeps the stamp`() {
        now = 0L
        val engine = StampingServerEngine(Inner(SttResult.failure(SttError.OTHER, "down")), holder) { 10 }
        engine.transcribe(request)
        assertEquals("a failed attempt keeps its cap for the phone decode", 70_000L, holder.remainingMs())
    }

    @Test
    fun `an exception propagates unchanged and keeps the stamp`() {
        now = 0L
        val boom = IllegalStateException("inner exploded")
        val engine = StampingServerEngine(Inner(null, boom), holder) { 10 }
        val thrown = assertThrows(IllegalStateException::class.java) { engine.transcribe(request) }
        assertSame("the exception is the inner one", boom, thrown)
        assertEquals("an exception keeps the stamp", 70_000L, holder.remainingMs())
    }

    @Test
    fun `the wait is read at each transcribe call`() {
        now = 0L
        var wait: Int? = 10
        val engine = StampingServerEngine(Inner(SttResult.failure(SttError.OTHER, "down")), holder) { wait }
        engine.transcribe(request)
        assertEquals("the first attempt uses 10 s", 70_000L, holder.remainingMs())
        wait = 20
        engine.transcribe(request)
        assertEquals("the second attempt reads the new wait", 80_000L, holder.remainingMs())
    }

    @Test
    fun `a null wait stamps no cap`() {
        now = 0L
        val engine = StampingServerEngine(Inner(SttResult.failure(SttError.OTHER, "down")), holder) { null }
        engine.transcribe(request)
        assertNull("a null wait gives no cap", holder.remainingMs())
    }
}
