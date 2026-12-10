package dev.breaker.dictation.stt.server

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The server wait on a target caps the attempt's overall deadline; a target with no wait is uncapped. */
class ServerWaitCapTest {

    private companion object {
        const val BASE = "https://example.test:8443"
        const val KEY = "canary key 7741"
        const val BOUNDARY = "0123456789abcdef"
        val BUDGET_USED = SttResult.Failure(SttError.TIMEOUT, FailureSentences.BUDGET_USED)
    }

    @Test
    fun `a two argument target has no wait cap`() {
        assertNull(ServerTarget(BASE, KEY).waitSeconds)
    }

    @Test
    fun `a wait shorter than the budget ends the enqueue at the wait`() {
        val ft = FakeTiming()
        val http = ScriptedHttp(
            listOf(ScriptedHttp.Step.ReplyAfter(3_500L, 202, accepted()), reply(200, done())),
            ft.clock,
        )
        val result = engineFor(http, ft.timing) { target(3) }.transcribe(request())
        assertEquals(BUDGET_USED, result)
        assertEquals(1, http.requests.size)
        assertTrue("no pause is asked for once the wait is spent", ft.sleeper.askedMs.isEmpty())
    }

    @Test
    fun `a wait shorter than the budget ends the polling at the wait`() {
        val ft = FakeTiming()
        val http = ScriptedHttp(
            listOf(reply(202, accepted()), queued(), queued(), queued(), reply(200, done())),
            ft.clock,
        )
        val result = engineFor(http, ft.timing) { target(3) }.transcribe(request())
        assertEquals(BUDGET_USED, result)
        assertEquals(listOf(500L, 750L, 1125L, 625L), ft.sleeper.askedMs)
        assertEquals(4, http.requests.size)
    }

    @Test
    fun `a wait longer than the budget changes nothing`() {
        val limits = ServerLimits(baseBudgetMs = 5_000L, clipFactor = 0, maxBudgetMs = 5_000L)
        val plain = ft5(limits) { ServerTarget(BASE, KEY) }
        val longer = ft5(limits) { target(60) }
        assertEquals(plain, longer)
    }

    @Test
    fun `the wait is read again at the start of each attempt`() {
        val ft = FakeTiming()
        val http = ScriptedHttp(
            listOf(ScriptedHttp.Step.ReplyAfter(3_500L, 202, accepted()), reply(202, accepted()), reply(200, done())),
            ft.clock,
        )
        var wait = 3
        val reads = AtomicInteger(0)
        val engine = engineFor(http, ft.timing, ServerLimits(clipFactor = 0)) {
            reads.incrementAndGet()
            target(wait)
        }
        assertEquals(BUDGET_USED, engine.transcribe(request()))
        wait = 60
        assertTrue("the second attempt with the new wait succeeds", engine.transcribe(request()) is SttResult.Success)
        assertEquals("the target was read once per attempt", 2, reads.get())
        assertEquals(3, http.requests.size)
    }

    @Test
    fun `the engine uses a wait outside three to sixty as given`() {
        val ft = FakeTiming()
        val http = ScriptedHttp(
            listOf(reply(202, accepted()), queued(), queued(), queued(), reply(200, done())),
            ft.clock,
        )
        val result = engineFor(http, ft.timing) { target(2) }.transcribe(request())
        assertEquals(BUDGET_USED, result)
        assertEquals("the two second wait ends the polling after two polls", listOf(500L, 750L, 750L), ft.sleeper.askedMs)
        assertEquals(3, http.requests.size)
    }

    /** Runs one attempt on its own fake clock and records what the caller can see of it. */
    private fun ft5(limits: ServerLimits, target: () -> ServerTarget): String {
        val ft = FakeTiming()
        val http = ScriptedHttp(listOf(ScriptedHttp.Step.ReplyAfter(5_000L, 202, accepted())), ft.clock)
        val result = engineFor(http, ft.timing, limits, target).transcribe(request())
        return "$result|${http.requests.size}|${ft.sleeper.askedMs}"
    }

    private fun target(seconds: Int): ServerTarget = ServerTarget(BASE, KEY, seconds)

    private fun engineFor(
        http: ServerHttp,
        timing: Timing,
        limits: ServerLimits = ServerLimits(),
        target: () -> ServerTarget,
    ): SttServerEngine = SttServerEngine(
        target = target,
        limits = limits,
        http = http,
        timing = timing,
        boundary = BoundarySource { BOUNDARY },
    )

    private fun request(): SttRequest = SttRequest(FloatArray(16_000), byteArrayOf(1, 2, 3), "small", "en")

    private fun reply(status: Int, body: String) = ScriptedHttp.Step.Reply(status, body)

    private fun queued() = reply(200, "{\"status\":\"queued\"}")

    private fun accepted(): String = "{\"job_id\":\"job-1\",\"status\":\"queued\"}"

    private fun done(): String =
        "{\"status\":\"done\",\"result\":{\"text\":\"hello\",\"language\":\"en\",\"segments\":[]}}"
}
