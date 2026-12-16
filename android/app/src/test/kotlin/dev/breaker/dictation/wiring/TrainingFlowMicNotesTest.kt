package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The microphone notes of one take over the fakes of [TrainingFlowRig]: a refused permission and an in-use microphone
 * at start, a microphone taken mid-take, a device failure mid-take, and a take that ended with a failure is not kept.
 * The capture reports its own end through the rig's [TrainingFlowRig.ends] before the stop. Real files in a temporary
 * folder; no thread.
 */
class TrainingFlowMicNotesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    /** A rig opened on the recording page, with the mic tapped and the take running. */
    private fun recording(): TrainingFlowRig {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        return r
    }

    private fun refusal(reason: MicSourceException.Reason): MicSourceException =
        MicSourceException("fake: the microphone was refused", reason = reason)

    @Test
    fun `a refused permission at start shows the permission note`() {
        val r = rig()
        r.capture.failStart = refusal(MicSourceException.Reason.PERMISSION_DENIED)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: a refused permission has the wrong note", TrainingControl.NOTE_MIC_PERMISSION, r.record().note)
        assertEquals("app: the mic was pushed for a take that did not start", emptyList<TileState>(), r.mic.states)
    }

    @Test
    fun `an in-use microphone at start shows the taken note`() {
        val r = rig()
        r.capture.failStart = refusal(MicSourceException.Reason.IN_USE_AT_OPEN)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: an in-use microphone has the wrong note", TrainingControl.NOTE_MIC_TAKEN, r.record().note)
        assertEquals("app: the mic was pushed for a take that did not start", emptyList<TileState>(), r.mic.states)
    }

    @Test
    fun `a microphone taken mid-take shows the taken mid-take note, not too short`() {
        val r = recording()
        r.capture.frame(FloatArray(100) { 0.5f })
        r.ends.deliver(refusal(MicSourceException.Reason.MICROPHONE_TAKEN))
        r.flow.micStop()
        r.settle()
        assertEquals("app: a microphone taken mid-take has the wrong note", TrainingControl.NOTE_MIC_TAKEN_MID_TAKE, r.record().note)
        assertFalse("app: a take taken mid-take was kept", r.record().kept)
    }

    @Test
    fun `a device failure mid-take shows the failed note`() {
        val r = recording()
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.ends.deliver(refusal(MicSourceException.Reason.DEVICE_FAILED))
        r.flow.micStop()
        r.settle()
        assertEquals("app: a device failure mid-take has the wrong note", TrainingControl.NOTE_MIC_FAILED, r.record().note)
    }

    @Test
    fun `a take that ended with a failure is not kept, even at half a second or more`() {
        val r = recording()
        r.capture.frame(FloatArray(16_000) { 0.5f })
        r.ends.deliver(refusal(MicSourceException.Reason.DEVICE_FAILED))
        r.flow.micStop()
        r.settle()
        assertFalse("app: a take that ended with a failure was kept", r.record().kept)
        assertEquals("app: a take that ended with a failure was stored", 0, r.record().stored)
        assertEquals("app: a take that ended with a failure has the wrong note", TrainingControl.NOTE_MIC_FAILED, r.record().note)
    }
}
