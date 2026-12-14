package dev.breaker.shared.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** `queue_position`: an integer of at least 1, present only while the job is queued. */
class JobQueuePositionTest {

    private fun refused(build: () -> Job): String {
        try {
            build()
        } catch (e: IllegalArgumentException) {
            return e.message.orEmpty()
        }
        fail("expected IllegalArgumentException")
        return ""
    }

    @Test
    fun `a queued job may carry its position`() {
        assertEquals(3, Job(status = JobStatus.QUEUED, queuePosition = 3).queuePosition)
    }

    @Test
    fun `a queued job may also carry none`() {
        assertNull(Job(status = JobStatus.QUEUED).queuePosition)
    }

    @Test
    fun `a position below one is refused`() {
        val message = refused { Job(status = JobStatus.QUEUED, queuePosition = 0) }
        assertTrue("message should name the position rule, was: $message", message.contains("queue position"))
    }

    @Test
    fun `a job that is not queued may not carry a position`() {
        val message = refused { Job(status = JobStatus.PROCESSING, queuePosition = 1) }
        assertTrue("message should name the position rule, was: $message", message.contains("queue position"))
    }
}
