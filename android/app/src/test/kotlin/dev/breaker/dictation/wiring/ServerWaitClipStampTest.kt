package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.model.serverWaitMs
import dev.breaker.dictation.core.port.SttEngine
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The phone's time after a failed server attempt counts from the same wait the server attempt had: the setting
 * plus the length of the clip. Without that, a long clip would use up the phone's time while the server still works.
 */
internal class ServerWaitClipStampTest {

    private var now: Long = 0L
    private val holder = ServerWaitHolder { now }

    @Test
    fun `a server that uses its whole wait on a long clip leaves the phone its full allowance`() {
        failAfter(serverWaitMs(10, 90_000L)).transcribe(clipOf(seconds = 90))
        assertEquals("the server attempt lasted the setting plus the clip", 100_000L, now)
        assertEquals(PHONE_ALLOWANCE_MS, holder.remainingMs())
    }

    @Test
    fun `a clip of no length leaves the wait as it is set`() {
        failAfter(0L).transcribe(SttRequest(FloatArray(1), byteArrayOf(1), "small", "en"))
        assertEquals(70_000L, holder.remainingMs())
    }

    @Test
    fun `the stamp stops growing at the ceiling of the wait`() {
        failAfter(0L).transcribe(clipOf(seconds = 600))
        assertEquals(360_000L, holder.remainingMs())
    }

    private fun failAfter(ms: Long): SttEngine {
        val failing = object : SttEngine {
            override fun transcribe(request: SttRequest): SttResult {
                now += ms
                return SttResult.failure(SttError.TIMEOUT, "too late (test)")
            }
        }
        return StampingServerEngine(failing, holder) { 10 }
    }

    private fun clipOf(seconds: Int): SttRequest =
        SttRequest(FloatArray(seconds * 16_000), byteArrayOf(1), "small", "en")
}
