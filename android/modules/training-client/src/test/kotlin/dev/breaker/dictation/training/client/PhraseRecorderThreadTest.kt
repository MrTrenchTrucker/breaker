package dev.breaker.dictation.training.client

import dev.breaker.dictation.core.model.PhraseKind
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recorder with a second thread playing the capture thread. Each test makes ONE extra
 * thread, waits for it with a bounded join, and never loops on a timer.
 *
 * Why a raw Thread and a latch (root AGENTS.md section 6): the thing under test is a plain
 * callback arriving on a platform thread the source owns, outside any coroutine, so the test
 * plays that thread with a real one. Each wait is on a signal (the latch, the thread's end);
 * the timeouts are generous safety nets only, never what is measured.
 */
class PhraseRecorderThreadTest {

    private companion object {
        /** A safety net for a weak, busy machine; a passing run never waits this long. */
        const val SAFETY_NET_MS: Long = 30_000L
    }

    private val source = ScriptedAudioSource()
    private val recorder = PhraseRecorder(source)
    private val failure = AtomicReference<Throwable?>(null)

    private fun capture(body: () -> Unit): Thread = Thread {
        try {
            body()
        } catch (thrown: Throwable) {
            failure.set(thrown)
        }
    }

    @Test
    fun `frames delivered from another thread while finishing give a consistent result`() {
        val firstFramesIn = CountDownLatch(1)
        recorder.start(PhraseKind.WAKE)
        val capturing = capture {
            repeat(60) { index ->
                source.deliver(FloatArray(1_000) { 0.5f })
                if (index == 19) firstFramesIn.countDown()
            }
        }
        capturing.start()
        assertTrue(firstFramesIn.await(SAFETY_NET_MS, TimeUnit.MILLISECONDS))

        val result = recorder.finish()
        capturing.join(SAFETY_NET_MS)

        assertFalse(capturing.isAlive)
        assertNull(failure.get())
        when (result) {
            is RecordResult.Accepted -> {
                val pcm = result.sample.pcm
                assertEquals(0, pcm.size % 1_000)
                assertTrue(pcm.size in 20_000..RecorderBounds.MAX_SAMPLES)
                assertTrue(pcm.all { it == 0.5f })
            }
            is RecordResult.Rejected -> assertEquals(RejectReason.TOO_LONG, result.reason)
        }
    }

    @Test
    fun `finish does not hold the lock while the source stops so a capture thread can still deliver`() {
        val blockedInsideStop = AtomicBoolean(true)
        recorder.start(PhraseKind.WAKE)
        source.deliverSamples(RecorderBounds.MIN_SAMPLES)
        source.onStop = {
            val capturing = capture { source.deliverTo(0, FloatArray(10) { 0.5f }) }
            capturing.start()
            capturing.join(SAFETY_NET_MS)
            blockedInsideStop.set(capturing.isAlive)
        }

        val result = recorder.finish()

        assertFalse("a capture thread was still blocked on the recorder's lock while the source stopped", blockedInsideStop.get())
        assertNull(failure.get())
        assertTrue(result is RecordResult.Accepted)
    }

    @Test
    fun `a frame from another thread after finish is dropped and the next recording is clean`() {
        recorder.start(PhraseKind.WAKE)
        source.deliverSamples(RecorderBounds.MIN_SAMPLES)
        recorder.finish()
        val late = capture { source.deliverTo(0, FloatArray(30_000) { 0.9f }) }
        late.start()
        late.join(SAFETY_NET_MS)
        recorder.start(PhraseKind.WAKE)
        source.deliverTo(1, FloatArray(RecorderBounds.MIN_SAMPLES) { 0.1f })

        val sample = (recorder.finish() as RecordResult.Accepted).sample

        assertFalse(late.isAlive)
        assertNull(failure.get())
        assertEquals(RecorderBounds.MIN_SAMPLES, sample.pcm.size)
    }
}
