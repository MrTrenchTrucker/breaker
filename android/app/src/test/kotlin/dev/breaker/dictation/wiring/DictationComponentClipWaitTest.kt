package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The length of the clip counts in the phone's time through the real component. The clip of this take is one block of
 * the test microphone, 80 ms, so the phone's time ends at 10 s + 80 ms + 60 s after the start of the server attempt.
 */
internal class DictationComponentClipWaitTest {

    @Test
    fun `one millisecond before the end the phone still runs`() {
        assertEquals("the clip's 80 ms belong to the phone's time", 1, phoneCallsWhenTheServerFailsAfter(70_079L))
    }

    @Test
    fun `at the end the phone does not run`() {
        assertEquals("the phone's time is over", 0, phoneCallsWhenTheServerFailsAfter(70_080L))
    }

    private fun phoneCallsWhenTheServerFailsAfter(ms: Long): Int {
        var nowMs = 0L
        val phone = FakeSttEngine(SttResult.Success("phone text"))
        val server = ClockAdvancingFailingServer { nowMs += ms }
        val rig = ServerWaitRig(SttMode.AUTO, server, phone, ServerWaitHolder { nowMs })
        try {
            rig.listen()
            rig.runner.finish()
            assertEquals("the server was tried once", 1, server.calls)
            return phone.calls
        } finally {
            rig.close()
        }
    }
}
