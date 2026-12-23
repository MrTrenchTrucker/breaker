package dev.breaker.dictation.ui

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.topLevelDeclarationsIn
import dev.breaker.dictation.ui.screen.training.TrainingActions
import dev.breaker.dictation.ui.screen.training.TrainingTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The shared surface of the training view, checked against its text: the top-level declarations of
 * the entry file, the action names the app binds, the codes of each family, and the mic words.
 */
class TrainingEntryShapeTest {

    private val entry: String by lazy { mainSourceOf("TrainingEntry.kt") }

    /** The public action names, in the order the control declares them. */
    private val publicActions = listOf(
        TrainingControl.ACTION_TRY_AGAIN,
        TrainingControl.ACTION_KEEP,
        TrainingControl.ACTION_DELETE_LAST,
        TrainingControl.ACTION_NEXT,
        TrainingControl.ACTION_CANCEL,
        TrainingControl.ACTION_START,
        TrainingControl.ACTION_STANDARD,
        TrainingControl.ACTION_STANDARD_YES,
        TrainingControl.ACTION_EVERYTHING,
        TrainingControl.ACTION_EVERYTHING_YES,
        TrainingControl.ACTION_AGAIN,
        TrainingControl.ACTION_AGAIN_YES,
    )

    /** Each code of one family must be distinct, start at zero, and run without a gap up to the family's size. */
    private fun assertFamily(family: String, codes: List<Int>) {
        assertEquals("$family codes are not distinct: $codes", codes.size, codes.toSet().size)
        assertEquals("$family codes do not start at zero: $codes", 0, codes.sorted().first())
        assertEquals("$family codes have a gap: $codes", (0 until codes.size).toList(), codes.sorted())
    }

    @Test
    fun `the entry file declares exactly the builder and the control at the top level`() {
        val declarations = topLevelDeclarationsIn(entry)
        assertEquals("top level declarations: $declarations", 2, declarations.size)
        assertTrue("no createTrainingView: $declarations", declarations.any { it.startsWith("fun createTrainingView(") })
        assertTrue("no TrainingControl: $declarations", declarations.any { it == "interface TrainingControl" })
    }

    @Test
    fun `a third top-level declaration in a sample is counted`() {
        val sample = "fun first() = 1\nfun second() = 2\nval third = 3\n"
        assertEquals(3, topLevelDeclarationsIn(sample).size)
    }

    @Test
    fun `every action name is distinct, starts with the training prefix, and is declared once in the file`() {
        assertEquals(12, publicActions.size)
        assertEquals("duplicate action names: $publicActions", publicActions.size, publicActions.toSet().size)
        for (name in publicActions) {
            assertTrue("$name lacks the training prefix", name.startsWith("training-"))
        }
        assertEquals("ACTION_ constants in the file", 12, entry.split("const val ACTION_").size - 1)
    }

    @Test
    fun `each training action equals its public twin`() {
        val twins = listOf(
            TrainingActions.TRY_AGAIN to TrainingControl.ACTION_TRY_AGAIN,
            TrainingActions.KEEP to TrainingControl.ACTION_KEEP,
            TrainingActions.DELETE_LAST to TrainingControl.ACTION_DELETE_LAST,
            TrainingActions.NEXT to TrainingControl.ACTION_NEXT,
            TrainingActions.CANCEL to TrainingControl.ACTION_CANCEL,
            TrainingActions.START to TrainingControl.ACTION_START,
            TrainingActions.STANDARD to TrainingControl.ACTION_STANDARD,
            TrainingActions.STANDARD_YES to TrainingControl.ACTION_STANDARD_YES,
            TrainingActions.EVERYTHING to TrainingControl.ACTION_EVERYTHING,
            TrainingActions.EVERYTHING_YES to TrainingControl.ACTION_EVERYTHING_YES,
            TrainingActions.AGAIN to TrainingControl.ACTION_AGAIN,
            TrainingActions.AGAIN_YES to TrainingControl.ACTION_AGAIN_YES,
        )
        assertEquals("twins", 12, twins.size)
        for ((internalName, publicName) in twins) {
            assertEquals("the twin of $publicName", publicName, internalName)
        }
    }

    @Test
    fun `the settings entry action is training-open and is no public action`() {
        assertEquals("training-open", TrainingActions.OPEN)
        assertTrue("training-open is a public action: $publicActions", TrainingActions.OPEN !in publicActions)
    }

    @Test
    fun `the codes of each family are distinct and start at zero`() {
        assertFamily(
            "NOTE",
            listOf(
                TrainingControl.NOTE_NONE, TrainingControl.NOTE_TOO_SHORT, TrainingControl.NOTE_TOO_LONG,
                TrainingControl.NOTE_SILENT, TrainingControl.NOTE_MIC_NOT_STARTED, TrainingControl.NOTE_MIC_TAKEN,
                TrainingControl.NOTE_MIC_PERMISSION, TrainingControl.NOTE_MIC_TAKEN_MID_TAKE,
                TrainingControl.NOTE_MIC_FAILED, TrainingControl.NOTE_NOT_SAVED, TrainingControl.NOTE_DELETED,
                TrainingControl.NOTE_DELETE_FAILED,
            ),
        )
        assertFamily(
            "STEP",
            listOf(
                TrainingControl.STEP_IDLE, TrainingControl.STEP_CHECKING_EARLIER, TrainingControl.STEP_UPLOADING,
                TrainingControl.STEP_QUEUED, TrainingControl.STEP_RUNNING, TrainingControl.STEP_DONE,
                TrainingControl.STEP_INSTALLING, TrainingControl.STEP_INSTALLED, TrainingControl.STEP_DELETING,
                TrainingControl.STEP_TO_STANDARD,
            ),
        )
        assertFamily(
            "FAIL",
            listOf(
                TrainingControl.FAIL_NONE, TrainingControl.FAIL_NOT_SIGNED_IN, TrainingControl.FAIL_NO_SERVER,
                TrainingControl.FAIL_TRY_LATER, TrainingControl.FAIL_TRAINING_FAILED, TrainingControl.FAIL_NEEDS_MORE,
                TrainingControl.FAIL_MODEL_REFUSED, TrainingControl.FAIL_THIS_PHONE, TrainingControl.FAIL_DELETE_PENDING,
                TrainingControl.FAIL_NOT_TURNED_ON, TrainingControl.FAIL_UPLOAD_REFUSED,
            ),
        )
        assertFamily(
            "CONFIRM",
            listOf(
                TrainingControl.CONFIRM_NONE, TrainingControl.CONFIRM_STANDARD, TrainingControl.CONFIRM_EVERYTHING,
                TrainingControl.CONFIRM_AGAIN,
            ),
        )
        assertFamily(
            "ROW",
            listOf(TrainingControl.ROW_HIDDEN, TrainingControl.ROW_STANDARD, TrainingControl.ROW_TRAINED, TrainingControl.ROW_LOCKED),
        )
    }

    @Test
    fun `the mic words are the training words`() {
        assertEquals("Record the phrase", TrainingControl.MIC_LABEL)
        assertEquals("Stop recording", TrainingControl.MIC_STOP_LABEL)
        assertEquals(TrainingTexts.MIC_LABEL, TrainingControl.MIC_LABEL)
        assertEquals(TrainingTexts.MIC_STOP_LABEL, TrainingControl.MIC_STOP_LABEL)
    }
}
