package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The recording page's notes after a take or a delete, and the controls that follow them.
 */
class TrainingRecordScreenNotesTest {

    private fun state(
        phrase: Int = 1,
        stored: Int = 0,
        recording: Boolean = false,
        kept: Boolean = false,
        note: RecordNote = RecordNote.NONE,
        anyStored: Boolean = stored > 0,
        canNext: Boolean = false,
    ): RecordState = RecordState(
        phrase = phrase, stored = stored, minimum = 10, usual = 15, most = 20, recording = recording,
        kept = kept, note = note, anyStored = anyStored, canNext = canNext,
    )

    private fun screen(s: RecordState): Screen = TrainingRecordScreen().render(s)

    private fun tree(s: RecordState): List<Node> = screen(s).nodes.flatMap { it.flatten() }

    private fun nodeOf(s: RecordState, id: String): Node? = tree(s).firstOrNull { it.id == id }

    private fun noteOf(s: RecordState): Label? = nodeOf(s, TrainingIds.RECORD_NOTE) as? Label

    private fun actionOf(s: RecordState, id: String): Action =
        nodeOf(s, id) as? Action ?: throw AssertionError("no action $id in ${tree(s).map { it.id }}")

    @Test
    fun eachRejectedTakeShowsItsNoteInDangerAndOffersTryAgain() {
        val rejected = listOf(
            RecordNote.TOO_SHORT to TrainingTexts.TOO_SHORT,
            RecordNote.TOO_LONG to TrainingTexts.TOO_LONG,
            RecordNote.SILENT to TrainingTexts.SILENT,
        )
        assertEquals(3, rejected.size)
        for ((note, words) in rejected) {
            val s = state(note = note)
            val line = noteOf(s) ?: throw AssertionError("no note line for $note")
            assertEquals("text for $note", words, line.text)
            assertEquals("role for $note", TypeRole.BODY, line.role)
            assertEquals("colour for $note", PaletteSlot.DANGER, line.color)
            val again = actionOf(s, TrainingIds.RECORD_TRY_AGAIN)
            assertEquals(TrainingTexts.TRY_AGAIN, again.text)
            assertEquals(KitLook.RAISED, again.kit)
            assertEquals(Emphasis.PRIMARY, again.emphasis)
            assertEquals(TrainingTexts.TRY_AGAIN_LABEL, again.description)
            assertEquals(ScreenIntent.Setup(TrainingActions.TRY_AGAIN), again.intent)
        }
    }

    @Test
    fun eachMicNoteAndNotSavedIsADangerLineWithoutTryAgain() {
        val others = listOf(
            RecordNote.MIC_NOT_STARTED to TrainingTexts.MIC_NOT_STARTED,
            RecordNote.MIC_TAKEN to TrainingTexts.MIC_TAKEN,
            RecordNote.MIC_PERMISSION to TrainingTexts.MIC_PERMISSION,
            RecordNote.MIC_TAKEN_MID_TAKE to TrainingTexts.MIC_TAKEN_MID_TAKE,
            RecordNote.MIC_FAILED to TrainingTexts.MIC_FAILED,
            RecordNote.NOT_SAVED to TrainingTexts.NOT_SAVED,
        )
        assertEquals(6, others.size)
        for ((note, words) in others) {
            val s = state(note = note, stored = 3, anyStored = true)
            val line = noteOf(s) ?: throw AssertionError("no note line for $note")
            assertEquals("text for $note", words, line.text)
            assertEquals("colour for $note", PaletteSlot.DANGER, line.color)
            assertNull("try again for $note", nodeOf(s, TrainingIds.RECORD_TRY_AGAIN))
        }
    }

    @Test
    fun aDeletedNoteIsATextLineAndADeleteFailureIsDanger() {
        val deleted = state(note = RecordNote.DELETED, stored = 2, anyStored = true)
        assertEquals(TrainingTexts.DELETED, noteOf(deleted)?.text)
        assertEquals(PaletteSlot.TEXT, noteOf(deleted)?.color)
        assertEquals(TypeRole.BODY, noteOf(deleted)?.role)
        val failed = state(note = RecordNote.DELETE_FAILED, stored = 2, anyStored = true)
        assertEquals(TrainingTexts.DELETE_FAILED, noteOf(failed)?.text)
        assertEquals(PaletteSlot.DANGER, noteOf(failed)?.color)
    }

    @Test
    fun noNoteMeansNoNoteLine() {
        assertNull(noteOf(state(note = RecordNote.NONE)))
    }

    @Test
    fun recordingHidesTheControlsThatFollowATake() {
        val s = state(stored = 3, anyStored = true, recording = true, note = RecordNote.TOO_SHORT, canNext = true)
        assertNull(nodeOf(s, TrainingIds.RECORD_TRY_AGAIN))
        assertNull(nodeOf(s, TrainingIds.RECORD_KEEP))
        assertNull(nodeOf(s, TrainingIds.RECORD_DELETE_LAST))
        assertNull(nodeOf(s, TrainingIds.RECORD_NEXT))
    }

    @Test
    fun keepIsNotOfferedWhileRecordingEvenWhenTheLastTakeWasKept() {
        val s = state(stored = 3, anyStored = true, kept = true, recording = true)
        assertNull(nodeOf(s, TrainingIds.RECORD_KEEP))
    }

    @Test
    fun withNothingStoredTheNothingYetLineShows() {
        val s = state(stored = 0, anyStored = false)
        assertEquals(TrainingTexts.NOTHING_YET, (nodeOf(s, TrainingIds.RECORD_EMPTY) as? Label)?.text)
    }
}
