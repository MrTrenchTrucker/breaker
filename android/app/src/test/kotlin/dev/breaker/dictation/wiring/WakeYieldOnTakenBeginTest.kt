package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.usecase.SendResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** A take port whose begin answers [answer] and does nothing else. */
private class BeginAnswersTake(private val answer: BeginResult) : TakePort {
    override val sessionState: DictationState = DictationState.IDLE

    override fun begin(): BeginResult = answer

    override fun finish(): FinishResult = FinishResult.Failed("not used")

    override fun send(): SendResult? = null

    override fun cancel() {}

    override fun resetAfterTaken() {}
}

/**
 * A begin refused because another app or a call holds the microphone must not bring idle listening back at once
 * (F37, ADR-056): it waits for the free microphone like a take cut by a taken microphone does. Every other
 * refused begin lets idle listening start again at once.
 */
class WakeYieldOnTakenBeginTest {
    private fun beginWith(rig: WakeRig, answer: BeginResult) {
        val port = PhraseTakePort(BeginAnswersTake(answer), rig.handler) {}
        rig.background.submit { port.begin() }
        rig.settle()
    }

    @Test
    fun `a begin refused as taken leaves the idle microphone closed and starts the free count`() {
        val rig = WakeRig().armed()
        beginWith(rig, BeginResult.Taken)
        assertEquals("app: the idle microphone was opened again at once after a taken begin", 1, rig.mic.starts)
        assertEquals("app: the idle microphone was not let go for the begin", 1, rig.mic.stops)
        assertEquals("app: a taken begin did not start the release watcher", 1, rig.watcher.starts)
    }

    @Test
    fun `idle listening comes back thirty free seconds after a taken begin`() {
        val rig = WakeRig().armed()
        beginWith(rig, BeginResult.Taken)
        rig.watcher.reportFree()
        rig.delayed.advance(WAKE_FREE_FOR_MS - 1)
        rig.settle()
        assertEquals("app: idle listening came back before thirty free seconds", 1, rig.mic.starts)
        rig.delayed.advance(1)
        rig.settle()
        assertEquals("app: idle listening did not come back after thirty free seconds", 2, rig.mic.starts)
    }

    @Test
    fun `a begin refused for another reason lets idle listening start again at once`() {
        val rig = WakeRig().armed()
        beginWith(rig, BeginResult.Refused("no model"))
        assertEquals("app: idle listening did not start again after a refused begin", 2, rig.mic.starts)
        assertEquals("app: a refused begin that is not a taken one started the release watcher", 0, rig.watcher.starts)
    }

    @Test
    fun `a begin that fails to start lets idle listening start again at once`() {
        val rig = WakeRig().armed()
        beginWith(rig, BeginResult.Failed("could not start"))
        assertEquals("app: idle listening did not start again after a failed begin", 2, rig.mic.starts)
        assertEquals("app: a failed begin started the release watcher", 0, rig.watcher.starts)
    }
}
