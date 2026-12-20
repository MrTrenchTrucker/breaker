package dev.breaker.dictation.wiring

import dev.breaker.dictation.training.client.SampleCounts
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The facts the flow hands to the pages: [recordFactsOf] and [trainFactsOf] map every field from its input, take the
 * limits from the real SampleCounts of the training client, and give the three flags (canNext, anyStored,
 * anythingToDelete) by the truth tables below.
 */
class TrainingFactsTest {

    @Test
    fun `the limits the app supplies are the real sample counts, which are ten, fifteen and twenty`() {
        assertEquals("app: the minimum is not ten", 10, SampleCounts.MIN_PER_PHRASE)
        assertEquals("app: the usual count is not fifteen", 15, SampleCounts.DEFAULT_PER_PHRASE)
        assertEquals("app: the most is not twenty", 20, SampleCounts.MAX_PER_PHRASE)
        val facts = recordFactsOf(1, TrainingCounts(0, 0, false), recording = false, kept = false, note = 0)
        assertEquals("app: the record page minimum is not the real minimum", SampleCounts.MIN_PER_PHRASE, facts.minimum)
        assertEquals("app: the record page usual is not the real usual", SampleCounts.DEFAULT_PER_PHRASE, facts.usual)
        assertEquals("app: the record page most is not the real most", SampleCounts.MAX_PER_PHRASE, facts.most)
    }

    @Test
    fun `the record facts carry the phone count of the phrase and the take limit in seconds`() {
        val counts = TrainingCounts(wake = 4, send = 7, trained = false, wakeOnPhone = 1, sendOnPhone = 0)
        val wake = recordFactsOf(1, counts, recording = false, kept = false, note = TrainingControl.NOTE_NONE)
        val send = recordFactsOf(2, counts, recording = false, kept = false, note = TrainingControl.NOTE_NONE)
        assertEquals("app: the wake phrase phone count is not its own", 1, wake.onPhone)
        assertEquals("app: the send phrase phone count is not its own", 0, send.onPhone)
        assertEquals("app: the shortest take is not 0.5 seconds", 0.5f, wake.minSeconds, 0f)
        assertEquals("app: the longest take is not 3 seconds", 3f, wake.maxSeconds, 0f)
    }

    @Test
    fun `every field of the record facts comes from its input for the wake phrase`() {
        val facts = recordFactsOf(1, TrainingCounts(4, 7, true), recording = true, kept = true, note = TrainingControl.NOTE_SILENT)
        assertEquals("app: phrase", 1, facts.phrase)
        assertEquals("app: stored is not the wake count", 4, facts.stored)
        assertTrue("app: recording", facts.recording)
        assertTrue("app: kept", facts.kept)
        assertEquals("app: note", TrainingControl.NOTE_SILENT, facts.note)
    }

    @Test
    fun `the record facts of the send phrase count the send recordings`() {
        val facts = recordFactsOf(2, TrainingCounts(4, 7, false), recording = false, kept = false, note = TrainingControl.NOTE_NONE)
        assertEquals("app: phrase", 2, facts.phrase)
        assertEquals("app: stored is not the send count", 7, facts.stored)
    }

    @Test
    fun `canNext is true exactly when the phrase has at least the minimum`() {
        val minimum = SampleCounts.MIN_PER_PHRASE
        assertFalse("app: nine recordings can go on", recordFactsOf(1, TrainingCounts(minimum - 1, 0, false), false, false, 0).canNext)
        assertTrue("app: ten recordings cannot go on", recordFactsOf(1, TrainingCounts(minimum, 0, false), false, false, 0).canNext)
        assertTrue("app: eleven recordings cannot go on", recordFactsOf(1, TrainingCounts(minimum + 1, 0, false), false, false, 0).canNext)
        assertFalse("app: the send count was read for the wake phrase", recordFactsOf(1, TrainingCounts(0, minimum, false), false, false, 0).canNext)
        assertTrue("app: the send count was not read for the send phrase", recordFactsOf(2, TrainingCounts(0, minimum, false), false, false, 0).canNext)
        assertFalse("app: the wake count was read for the send phrase", recordFactsOf(2, TrainingCounts(minimum, 0, false), false, false, 0).canNext)
    }

    @Test
    fun `anyStored is true when a recording of either phrase exists and a trained model alone does not count`() {
        assertFalse("app: nothing stored but anyStored", recordFactsOf(1, TrainingCounts(0, 0, false), false, false, 0).anyStored)
        assertFalse("app: only a trained model but anyStored", recordFactsOf(1, TrainingCounts(0, 0, true), false, false, 0).anyStored)
        assertTrue("app: one wake recording but not anyStored", recordFactsOf(1, TrainingCounts(1, 0, false), false, false, 0).anyStored)
        assertTrue("app: one send recording but not anyStored", recordFactsOf(2, TrainingCounts(0, 1, false), false, false, 0).anyStored)
        assertTrue("app: both phrases but not anyStored", recordFactsOf(1, TrainingCounts(3, 2, true), false, false, 0).anyStored)
    }

    @Test
    fun `every field of the train facts comes from its input`() {
        val facts = trainFactsOf(TrainingCounts(4, 7, true), TrainingControl.STEP_RUNNING, TrainingControl.FAIL_TRY_LATER, plainHttp = true, confirm = TrainingControl.CONFIRM_EVERYTHING)
        assertEquals("app: wakeStored", 4, facts.wakeStored)
        assertEquals("app: sendStored", 7, facts.sendStored)
        assertEquals("app: minimum is not the real minimum", SampleCounts.MIN_PER_PHRASE, facts.minimum)
        assertEquals("app: step", TrainingControl.STEP_RUNNING, facts.step)
        assertEquals("app: failure", TrainingControl.FAIL_TRY_LATER, facts.failure)
        assertTrue("app: plainHttp", facts.plainHttp)
        assertTrue("app: usingTrained", facts.usingTrained)
        assertEquals("app: confirm", TrainingControl.CONFIRM_EVERYTHING, facts.confirm)
    }

    @Test
    fun `anythingToDelete is true when a recording or a trained model exists and false with nothing`() {
        assertFalse("app: nothing at all but anythingToDelete", trainFactsOf(TrainingCounts(0, 0, false), 0, 0, false, 0).anythingToDelete)
        assertTrue("app: only a trained model but not anythingToDelete", trainFactsOf(TrainingCounts(0, 0, true), 0, 0, false, 0).anythingToDelete)
        assertTrue("app: one wake recording but not anythingToDelete", trainFactsOf(TrainingCounts(1, 0, false), 0, 0, false, 0).anythingToDelete)
        assertTrue("app: one send recording but not anythingToDelete", trainFactsOf(TrainingCounts(0, 1, false), 0, 0, false, 0).anythingToDelete)
        assertTrue("app: both and a model but not anythingToDelete", trainFactsOf(TrainingCounts(1, 1, true), 0, 0, false, 0).anythingToDelete)
    }

    @Test
    fun `the train facts keep plainHttp and usingTrained apart`() {
        val plainOnly = trainFactsOf(TrainingCounts(0, 0, false), 0, 0, plainHttp = true, confirm = 0)
        assertTrue("app: plainHttp was lost", plainOnly.plainHttp)
        assertFalse("app: plainHttp leaked into usingTrained", plainOnly.usingTrained)
        val trainedOnly = trainFactsOf(TrainingCounts(0, 0, true), 0, 0, plainHttp = false, confirm = 0)
        assertFalse("app: usingTrained leaked into plainHttp", trainedOnly.plainHttp)
        assertTrue("app: usingTrained was lost", trainedOnly.usingTrained)
    }
}
