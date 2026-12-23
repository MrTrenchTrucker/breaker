package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Test

/** The one answer of one call: the first one counts, and a block that throws or is refused is answered with the broken one. No thread. */
class OneAnswerTest {
    private val worker = ManualBackground()
    private val main = ManualMain()
    private val told: MutableList<Int> = ArrayList()
    private val answer: OneAnswer<Int> = OneAnswer(main, BROKEN) { told.add(it) }

    private fun runAll() {
        worker.runAll()
        main.drain()
    }

    @Test
    fun `an answer is given once whatever follows it`() {
        answer.on(worker) {
            answer.tell(1)
            answer.tell(2)
            error("the block breaks after its answer")
        }
        runAll()
        assertEquals("app: one call has more than one answer, or not its first one", listOf(1), told)
    }

    @Test
    fun `a block that throws is answered with the broken answer`() {
        answer.on(worker) { error("the block breaks before its answer") }
        runAll()
        assertEquals("app: a block that throws has no broken answer", listOf(BROKEN), told)
    }

    @Test
    fun `a block that the worker refuses is answered and does not run`() {
        worker.submitError = IllegalStateException("the worker is closed")
        answer.on(worker) { answer.tell(1) }
        runAll()
        assertEquals("app: a refused block has no broken answer", listOf(BROKEN), told)
    }

    @Test
    fun `a guard answers a throw with the line it is given`() {
        answer.guard(3) { error("the block breaks") }
        runAll()
        assertEquals("app: the guard lost the answer it is given", listOf(3), told)
    }

    private companion object {
        const val BROKEN: Int = -1
    }
}
