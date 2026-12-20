package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The foreground + two-hour rule, driven by a fake clock, a fake post and a fake asker. */
class ServiceStatusScheduleTest {

    private val post = FakeDelayedPost()
    private val asker = FakeAsker()
    private val twoHours: Long = 2 * 60 * 60 * 1000L

    private fun schedule(
        asked: () -> Boolean = { true },
        scripted: ServiceStatusAsker = asker,
        background: Background = InlineBackground,
        main: MainPost = StatusInlineMain,
        onAnswer: (ServiceStatusAnswer) -> Unit = {},
    ): ServiceStatusSchedule = ServiceStatusSchedule(scripted, asked, background, main, post, statusClock(post), onAnswer)

    @Test
    fun `it asks once on the foreground and arms the next ask two hours out`() {
        val answers = mutableListOf<ServiceStatusAnswer>()
        val schedule = schedule(onAnswer = { answers.add(it) })
        schedule.onResume()
        assertEquals(1, asker.asks)
        assertEquals("the next ask is armed two hours after the one that just ran", twoHours, post.posts.single().dueAt)
        assertEquals(1, answers.size)
        schedule.onResume()
        assertEquals("a second foreground without a pause does not ask twice", 1, asker.asks)
    }

    @Test
    fun `it asks again when the clock reaches the two-hour mark`() {
        schedule().onResume()
        post.advance(twoHours)
        assertEquals(2, asker.asks)
    }

    @Test
    fun `it does not ask before two hours`() {
        schedule().onResume()
        post.advance(twoHours - 1)
        assertEquals(1, asker.asks)
    }

    @Test
    fun `it stops asking when the launcher is paused`() {
        val schedule = schedule()
        schedule.onResume()
        post.advance(twoHours)
        assertEquals(2, asker.asks)
        schedule.onPause()
        assertTrue("the queued block is taken back", post.posts.last().cancelled)
        post.fireStale()
        assertEquals("nothing runs while the app is not resumed", 2, asker.asks)
    }

    @Test
    fun `it asks nothing when the caller is not asking`() {
        schedule(asked = { false }).onResume()
        assertEquals(0, asker.asks)
        assertTrue("nothing is queued while the caller is not asking", post.posts.isEmpty())
    }

    @Test
    fun `it asks on the next foreground once the caller is asking again`() {
        var allowed = false
        val schedule = schedule(asked = { allowed })
        schedule.onResume()
        assertEquals(0, asker.asks)
        allowed = true
        schedule.onPause()
        schedule.onResume()
        assertEquals(1, asker.asks)
    }

    @Test
    fun `a failure is a state, not a crash`() {
        asker.answers.add(ServiceStatusAnswer.Failed)
        val answers = mutableListOf<ServiceStatusAnswer>()
        schedule(onAnswer = { answers.add(it) }).onResume()
        assertEquals(listOf<ServiceStatusAnswer>(ServiceStatusAnswer.Failed), answers)
        assertEquals(1, asker.asks)
        post.advance(twoHours)
        assertEquals("a failure does not stop the next ask", 2, asker.asks)
    }

    @Test
    fun `the ask runs on the background and its answer reaches the caller through the main post`() {
        val background = StatusQueuedBackground()
        val main = StatusQueuedMain()
        val answers = mutableListOf<ServiceStatusAnswer>()
        schedule(background = background, main = main, onAnswer = { answers.add(it) }).onResume()
        assertEquals("the asker is not called on the calling thread", 0, asker.asks)
        assertEquals("one ask is queued for the background", 1, background.queue.size)
        background.runAll()
        assertEquals("the asker runs once the background runs", 1, asker.asks)
        assertTrue("the answer is not handed over before the main post runs", answers.isEmpty())
        main.runAll()
        assertEquals(listOf<ServiceStatusAnswer>(ServiceStatusAnswer.Failed), answers)
    }

    @Test
    fun `a RuntimeException from the asker becomes a failed answer and never escapes the resume`() {
        val answers = mutableListOf<ServiceStatusAnswer>()
        asker.thrown = IllegalStateException("the asker threw")
        schedule(onAnswer = { answers.add(it) }).onResume()
        assertEquals(listOf<ServiceStatusAnswer>(ServiceStatusAnswer.Failed), answers)
        assertEquals(1, asker.asks)
    }

    @Test
    fun `an Error from the asker is not swallowed and its failed answer is delivered`() {
        val answers = mutableListOf<ServiceStatusAnswer>()
        asker.thrown = OutOfMemoryError("the asker ran out of memory")
        try {
            schedule(onAnswer = { answers.add(it) }).onResume()
            fail("the Error must reach the caller")
        } catch (_: OutOfMemoryError) {
            assertEquals(listOf<ServiceStatusAnswer>(ServiceStatusAnswer.Failed), answers)
        }
    }

    @Test
    fun `an answer that arrives after the launcher is paused is dropped`() {
        val background = StatusQueuedBackground()
        val main = StatusQueuedMain()
        val answers = mutableListOf<ServiceStatusAnswer>()
        val schedule = schedule(background = background, main = main, onAnswer = { answers.add(it) })
        schedule.onResume()
        schedule.onPause()
        background.runAll()
        main.runAll()
        assertTrue("an answer that arrives after the pause is not shown", answers.isEmpty())
    }

    @Test
    fun `a resume while an ask is pending does not start a second ask`() {
        val background = StatusQueuedBackground()
        val main = StatusQueuedMain()
        val schedule = schedule(background = background, main = main)
        schedule.onResume()
        schedule.onPause()
        schedule.onResume()
        assertEquals("the second resume queues no second ask", 1, background.queue.size)
        background.runAll()
        main.runAll()
        assertEquals(1, asker.asks)
    }

    @Test
    fun `an answer that arrives after a newer resume is dropped and the next ask is armed`() {
        val background = StatusQueuedBackground()
        val main = StatusQueuedMain()
        val answers = mutableListOf<ServiceStatusAnswer>()
        val schedule = schedule(background = background, main = main, onAnswer = { answers.add(it) })
        schedule.onResume()
        schedule.onPause()
        schedule.onResume()
        background.runAll()
        main.runAll()
        assertTrue("an answer from the earlier resume is not shown", answers.isEmpty())
        assertEquals("the next ask is armed two hours out", twoHours, post.posts.single().dueAt)
    }

    @Test
    fun `the two-hour rule holds when the ask runs on the background`() {
        val background = StatusQueuedBackground()
        val main = StatusQueuedMain()
        schedule(background = background, main = main).onResume()
        background.runAll()
        main.runAll()
        post.advance(twoHours - 1)
        assertEquals("nothing is asked before two hours", 1, asker.asks)
        post.advance(1)
        assertEquals("the due ask is queued on the background, not run here", 1, asker.asks)
        background.runAll()
        assertEquals(2, asker.asks)
    }

    @Test
    fun `a background that refuses the ask leaves no ask in flight`() {
        val background = StatusQueuedBackground()
        val schedule = schedule(background = background)
        background.refusal = IllegalStateException("the background refused the ask")
        try {
            schedule.onResume()
            fail("the refusal must reach the caller")
        } catch (_: IllegalStateException) {
            assertEquals("a refused ask is not queued", 0, background.queue.size)
        }
        background.refusal = null
        schedule.onPause()
        schedule.onResume()
        assertEquals("the next resume asks again", 1, background.queue.size)
    }
}
