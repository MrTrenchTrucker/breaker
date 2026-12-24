package dev.breaker.dictation.stt.server

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** A server whose transcription is switched off answers the upload with a 503 and a reason of its own. */
class SwitchedOffAnswerTest {

    @Test
    fun `a 503 with a reason is a server that takes no work, sent once, with the reason kept out of the sentence`() {
        val timing = FakeTiming()
        val http = ScriptedHttp(listOf(ScriptedHttp.Step.Reply(503, """{"error":"transcription is switched off"}""")), timing.clock)
        val engine = SttServerEngine(
            serverUrl = { "https://example.test:8443" },
            apiKey = { "test-key" },
            limits = ServerLimits(),
            http = http,
            timing = timing.timing,
            boundary = BoundarySource { "0123456789abcdef" },
        )
        val result = engine.transcribe(SttRequest(FloatArray(16_000), byteArrayOf(1, 2, 3), "small", "en"))
        assertEquals(SttResult.Failure(SttError.SERVER_UNREACHABLE, "The server is not taking work right now."), result)
        assertEquals("stt-server: the recording must be sent once", 1, http.requests.size)
    }
}
