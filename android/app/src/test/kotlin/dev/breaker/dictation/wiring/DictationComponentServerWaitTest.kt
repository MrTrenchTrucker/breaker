package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The live path through the real component: an AUTO take whose server attempt fails decides the phone attempt
 * from the server wait holder, and a LOCAL take starts with no stamp left from an earlier take. The clock is a
 * test variable; nothing waits on a clock.
 */
internal class DictationComponentServerWaitTest {

    @Test
    fun `a server failure after the wait and the allowance gives the phone no time`() {
        var nowMs = 0L
        val serverWait = ServerWaitHolder { nowMs }
        val phone = FakeSttEngine(SttResult.Success("phone text"))
        // The wait of 10 s, the clip of 80 ms (one block of the test microphone), the phone's 60 s, and 1 ms.
        val server = ClockAdvancingFailingServer { nowMs += 70_081L }
        val rig = ServerWaitRig(SttMode.AUTO, server, phone, serverWait)
        try {
            rig.listen()
            rig.runner.finish()
            assertEquals("the server was tried once", 1, server.calls)
            assertEquals("the phone must not run once the cap has no time left", 0, phone.calls)
        } finally {
            rig.close()
        }
    }

    @Test
    fun `a server failure one second in leaves the phone its cap`() {
        var nowMs = 0L
        val serverWait = ServerWaitHolder { nowMs }
        val phone = FakeSttEngine(SttResult.Success("phone text"))
        val server = ClockAdvancingFailingServer { nowMs += 1_000L }
        val rig = ServerWaitRig(SttMode.AUTO, server, phone, serverWait)
        try {
            rig.listen()
            rig.runner.finish()
            assertEquals("the server was tried once", 1, server.calls)
            assertEquals("with time left the phone runs once", 1, phone.calls)
        } finally {
            rig.close()
        }
    }

    @Test
    fun `a local take starts with a stale stamp cleared`() {
        var nowMs = 0L
        val serverWait = ServerWaitHolder { nowMs }
        val phone = FakeSttEngine(SttResult.Success("phone text"))
        val rig = ServerWaitRig(SttMode.LOCAL, FakeSttEngine(SttResult.Success("from the server")), phone, serverWait)
        try {
            serverWait.begin(10)
            rig.listen()
            assertNull("the audio start of a local take clears the stale stamp", serverWait.consumeRemainingMs())
        } finally {
            rig.close()
        }
    }
}
