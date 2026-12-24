package dev.breaker.dictation.stt.server

import dev.breaker.dictation.core.model.MAX_SERVER_WAIT_MS
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.model.serverWaitMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server wait grows with the clip: a long recording gets the time to be sent and transcribed. */
class ServerWaitClipTest {

    private companion object {
        const val SAMPLE_RATE = 16_000
        val BUDGET_USED = SttResult.Failure(SttError.TIMEOUT, FailureSentences.BUDGET_USED)
    }

    @Test
    fun `the wait is the setting plus the length of the clip`() {
        assertEquals(10_000L, serverWaitMs(10, 0L))
        assertEquals(100_000L, serverWaitMs(10, 90_000L))
        assertEquals(63_000L, serverWaitMs(3, 60_000L))
    }

    @Test
    fun `the wait stops growing at the ceiling`() {
        assertEquals(299_999L, serverWaitMs(60, 239_999L))
        assertEquals(300_000L, serverWaitMs(60, 240_000L))
        assertEquals(300_000L, serverWaitMs(60, 240_001L))
        assertEquals(300_000L, serverWaitMs(3, Long.MAX_VALUE))
    }

    @Test
    fun `a negative clip counts as zero`() {
        assertEquals(10_000L, serverWaitMs(10, -1L))
        assertEquals(10_000L, serverWaitMs(10, Long.MIN_VALUE))
    }

    @Test
    fun `the ceiling of the wait is the largest budget of a call`() {
        assertEquals(ServerLimits().maxBudgetMs, MAX_SERVER_WAIT_MS)
    }

    @Test
    fun `a long clip is still waited for after the bare wait is over`() {
        val ft = FakeTiming()
        val result = engine(ft).transcribe(clipOf(seconds = 90))
        assertTrue("the answer came after ${ft.sleeper.askedMs.sum()} ms", result is SttResult.Success)
        assertTrue("the answer came after the bare wait", ft.sleeper.askedMs.sum() > 10_000L)
    }

    @Test
    fun `the same answer is too late for a clip of no length`() {
        val ft = FakeTiming()
        assertEquals(BUDGET_USED, engine(ft).transcribe(SttRequest(FloatArray(1), byteArrayOf(1), "small", "en")))
        assertEquals("the bare wait is spent to the end", 10_000L, ft.sleeper.askedMs.sum())
    }

    /** An engine with a ten second wait and a server that has the text ready after about sixteen seconds. */
    private fun engine(ft: FakeTiming): SttServerEngine {
        val queued = ScriptedHttp.Step.Reply(200, "{\"status\":\"queued\"}")
        val accepted = ScriptedHttp.Step.Reply(202, "{\"job_id\":\"job-1\",\"status\":\"queued\"}")
        val done = ScriptedHttp.Step.Reply(
            200,
            "{\"status\":\"done\",\"result\":{\"text\":\"hello\",\"language\":\"en\",\"segments\":[]}}",
        )
        return SttServerEngine(
            target = { ServerTarget("https://example.test:8443", "canary key 7741", 10) },
            limits = ServerLimits(),
            http = ScriptedHttp(listOf(accepted) + List(9) { queued } + done, ft.clock),
            timing = ft.timing,
            boundary = BoundarySource { "0123456789abcdef" },
        )
    }

    private fun clipOf(seconds: Int): SttRequest =
        SttRequest(FloatArray(seconds * SAMPLE_RATE), byteArrayOf(1, 2, 3), "small", "en")
}
