package dev.breaker.dictation.ui.screen.training

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Every word the training screens show is the approved word, character for character.
 *
 * Each word set compares its [TrainingTexts] constants and function results with the approved
 * table. A reflection test lists every string constant of [TrainingTexts] and checks that the table
 * and the constants name the same set, with the same text.
 */
class TrainingTextsApprovedWordsTest {

    private fun w(id: String, constant: String): String = TrainingApprovedWords.word(id, constant)

    /** The string constants of [TrainingTexts] by name, read through reflection. */
    private fun constantsOf(): Map<String, String> = TrainingTexts::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        .associate { it.name to (it.get(null) as String) }

    /**
     * The problems between the constants and the table: a constant the table does not list, a table
     * entry with no constant, and a constant whose text differs from the approved text.
     */
    private fun wordProblems(constants: Map<String, String>, table: List<ApprovedWord>): List<String> {
        val problems = mutableListOf<String>()
        val listed = table.map { it.constant }.toSet()
        constants.keys.filter { it !in listed }.forEach { problems += "constant $it is not in the approved table" }
        listed.filter { it !in constants }.forEach { problems += "the table lists $it, which is not a constant" }
        table.forEach { entry ->
            val value = constants[entry.constant]
            if (value != null && value != entry.text) problems += "${entry.constant} differs from its approved text under ${entry.id}"
        }
        return problems
    }

    @Test
    fun u1Through4TitleSettingsHelpAndPhrases() {
        assertEquals(w("U1", "TITLE"), TrainingTexts.TITLE)
        assertEquals(w("U3", "TITLE"), TrainingTexts.TITLE)
        assertEquals(w("U1", "SETTINGS_HELP"), TrainingTexts.SETTINGS_HELP)
        assertEquals(w("U4a", "PHRASE_1"), TrainingTexts.PHRASE_1)
        assertEquals(w("U4b", "PHRASE_2"), TrainingTexts.PHRASE_2)
        assertEquals(w("U4a", "SAY_THIS_PHRASE"), TrainingTexts.SAY_THIS_PHRASE)
        assertEquals(w("U4c", "PHRASE_1_OF_2"), TrainingTexts.phraseOf(1))
        assertEquals(w("U4c", "PHRASE_2_OF_2"), TrainingTexts.phraseOf(2))
        assertEquals(w("U4a", "PHRASE_1"), TrainingTexts.phraseWord(1))
        assertEquals(w("U4b", "PHRASE_2"), TrainingTexts.phraseWord(2))
    }

    @Test
    fun u5Through8SurroundingsCountsAndRecordNotes() {
        assertEquals(w("U5", "SURROUNDINGS"), TrainingTexts.SURROUNDINGS)
        assertEquals("{n} of 15 recorded".replace("{n}", "3"), TrainingTexts.progressLine(3, 15, 20))
        assertEquals("{n} recorded. Add more if you like, up to 20.".replace("{n}", "15"), TrainingTexts.progressLine(15, 15, 20))
        assertEquals("20 recorded. That is the most.", TrainingTexts.progressLine(20, 15, 20))
        assertEquals("0 of 15 recordings made for this phrase", TrainingTexts.progressDescription(0, 15, 20))
        assertEquals("3 of 15 recordings made for this phrase", TrainingTexts.progressDescription(3, 15, 20))
        assertEquals("14 of 15 recordings made for this phrase", TrainingTexts.progressDescription(14, 15, 20))
        assertEquals("15 recordings made for this phrase. You can add more, up to 20.", TrainingTexts.progressDescription(15, 15, 20))
        assertEquals("19 recordings made for this phrase. You can add more, up to 20.", TrainingTexts.progressDescription(19, 15, 20))
        assertEquals("20 recordings made for this phrase. That is the most.", TrainingTexts.progressDescription(20, 15, 20))
        assertEquals("At least 10 are needed.", TrainingTexts.extraLine(9, 10))
        assertNull(TrainingTexts.extraLine(10, 10))
        assertEquals(w("U7a", "RECORD"), TrainingTexts.RECORD)
        assertEquals(w("U7b", "STOP"), TrainingTexts.STOP)
        assertEquals(w("U7c", "TRY_AGAIN"), TrainingTexts.TRY_AGAIN)
        assertEquals(w("U7d", "KEEP"), TrainingTexts.KEEP)
        assertEquals(w("U7e", "CANCEL"), TrainingTexts.CANCEL)
        assertEquals(w("U7f", "NEXT_PHRASE"), TrainingTexts.NEXT_PHRASE)
        assertEquals(w("U7f", "DONE_RECORDING"), TrainingTexts.DONE_RECORDING)
        assertEquals(w("U8a", "TOO_SHORT"), TrainingTexts.TOO_SHORT)
        assertEquals(w("U8b", "TOO_LONG"), TrainingTexts.TOO_LONG)
        assertEquals(w("U8c", "SILENT"), TrainingTexts.SILENT)
        assertEquals(w("U8d", "MIC_NOT_STARTED"), TrainingTexts.MIC_NOT_STARTED)
        assertEquals(w("U8e", "MIC_TAKEN"), TrainingTexts.MIC_TAKEN)
        assertEquals(w("U8f", "MIC_PERMISSION"), TrainingTexts.MIC_PERMISSION)
    }

    @Test
    fun u9Through10DeleteControlsNoticesAndStayLine() {
        assertEquals(w("U9a", "DELETE_LAST"), TrainingTexts.DELETE_LAST)
        assertEquals(w("U9b", "DELETE"), TrainingTexts.DELETE)
        assertEquals(w("U9b", "CANCEL"), TrainingTexts.CANCEL)
        assertEquals(w("U9c", "DELETED"), TrainingTexts.DELETED)
        assertEquals(w("U9c", "DELETE_FAILED"), TrainingTexts.DELETE_FAILED)
        assertEquals(w("U9e", "SENT_TO_SERVER"), TrainingTexts.SENT_TO_SERVER)
        assertEquals(w("U10", "STAY_NOTE"), TrainingTexts.STAY_NOTE)
    }

    @Test
    fun u11Through14NotEnoughAndTheStepLines() {
        val template = "Not enough yet. Record at least 10 of each phrase. Breaker Breaker: {a} so far. And I'm Gone: {b} so far."
        assertEquals(template.replace("{a}", "3").replace("{b}", "4"), TrainingTexts.notEnoughLine(10, 3, 4))
        assertEquals(w("U12a", "START"), TrainingTexts.START)
        assertEquals(w("U12b", "START_NOTE"), TrainingTexts.START_NOTE)
        assertEquals(w("U13a", "UPLOADING"), TrainingTexts.UPLOADING)
        assertEquals(w("U13b", "QUEUED"), TrainingTexts.QUEUED)
        assertEquals(w("U13c", "RUNNING"), TrainingTexts.RUNNING)
        assertEquals(w("U14a", "DONE"), TrainingTexts.DONE)
        assertEquals(w("U14b", "INSTALLING"), TrainingTexts.INSTALLING)
    }

    @Test
    fun u15Through16FailureLinesAndInstalled() {
        assertEquals(w("U15a", "NOT_SIGNED_IN"), TrainingTexts.NOT_SIGNED_IN)
        assertEquals(w("U15b", "NO_SERVER"), TrainingTexts.NO_SERVER)
        assertEquals(w("U15c", "TRY_LATER"), TrainingTexts.TRY_LATER)
        assertEquals(w("U15d", "TRAINING_FAILED"), TrainingTexts.TRAINING_FAILED)
        assertEquals(w("U15e", "NEEDS_MORE"), TrainingTexts.NEEDS_MORE)
        assertEquals(w("U15f", "MODEL_REFUSED"), TrainingTexts.MODEL_REFUSED)
        assertEquals(w("U15g", "NOT_SAVED"), TrainingTexts.NOT_SAVED)
        assertEquals(w("U15h", "NOT_SAVED"), TrainingTexts.NOT_SAVED)
        assertEquals(w("U15i", "DELETE_PENDING"), TrainingTexts.DELETE_PENDING)
        assertEquals(w("U15j", "UPLOAD_REFUSED"), TrainingTexts.UPLOAD_REFUSED)
        assertEquals(w("U16a", "INSTALLED"), TrainingTexts.INSTALLED)
        assertEquals(w("U16b", "NOT_TURNED_ON"), TrainingTexts.NOT_TURNED_ON)
    }

    @Test
    fun u17Through22ModelLineStandardAndEverythingConfirmsPrivacyAndMic() {
        assertEquals(w("U17", "USING_TRAINED"), TrainingTexts.usingLine(true))
        assertEquals(w("U17", "USING_STANDARD"), TrainingTexts.usingLine(false))
        assertEquals(w("U18a", "STANDARD_CONTROL"), TrainingTexts.STANDARD_CONTROL)
        assertEquals(w("U18b", "STANDARD_ASK"), TrainingTexts.STANDARD_ASK)
        assertEquals(w("U18b", "STANDARD_NOTE"), TrainingTexts.STANDARD_NOTE)
        assertEquals(w("U18b", "USE_STANDARD"), TrainingTexts.USE_STANDARD)
        assertEquals(w("U19a", "EVERYTHING_CONTROL"), TrainingTexts.EVERYTHING_CONTROL)
        assertEquals(w("U19b", "EVERYTHING_ASK"), TrainingTexts.EVERYTHING_ASK)
        assertEquals(w("U19b", "EVERYTHING_NOTE"), TrainingTexts.EVERYTHING_NOTE)
        assertEquals(w("U19c", "DELETE_PENDING"), TrainingTexts.DELETE_PENDING)
        assertEquals(w("U20", "PRIVACY"), TrainingTexts.PRIVACY)
        assertEquals(w("U21", "MIC_LABEL"), TrainingTexts.MIC_LABEL)
        assertEquals(w("U21", "MIC_STOP_LABEL"), TrainingTexts.MIC_STOP_LABEL)
        assertEquals(w("U21", "TRY_AGAIN_LABEL"), TrainingTexts.TRY_AGAIN_LABEL)
        assertEquals(w("U21", "KEEP_LABEL"), TrainingTexts.KEEP_LABEL)
        assertEquals(w("U21", "DELETE_LAST_LABEL"), TrainingTexts.DELETE_LAST_LABEL)
        assertEquals(w("U22", "RECORDING_LINE"), TrainingTexts.RECORDING_LINE)
    }

    @Test
    fun m1Through6NothingYetMidTakeCheckingMicFailedVoiceOffAndHeadings() {
        assertEquals(w("M1", "NOTHING_YET"), TrainingTexts.NOTHING_YET)
        assertEquals(w("M2", "MIC_TAKEN_MID_TAKE"), TrainingTexts.MIC_TAKEN_MID_TAKE)
        assertEquals(w("M3", "CHECKING_EARLIER"), TrainingTexts.CHECKING_EARLIER)
        assertEquals(w("M8", "DELETING"), TrainingTexts.DELETING)
        assertEquals(w("M9", "TO_STANDARD"), TrainingTexts.TO_STANDARD)
        assertEquals(w("M4", "MIC_FAILED"), TrainingTexts.MIC_FAILED)
        assertEquals(w("M5", "VOICE_OFF"), TrainingTexts.VOICE_OFF)
        assertEquals(w("M6", "RECORD_HEADING"), TrainingTexts.RECORD_HEADING)
        assertEquals(w("M6", "TRAIN_HEADING"), TrainingTexts.TRAIN_HEADING)
    }

    @Test
    fun p1Through2PlainHttpLines() {
        assertEquals(w("P1", "PLAIN_HTTP_START"), TrainingTexts.PLAIN_HTTP_START)
        assertEquals(w("P2", "PLAIN_HTTP_REFUSED"), TrainingTexts.PLAIN_HTTP_REFUSED)
    }

    @Test
    fun everyStringConstantIsListedWithItsApprovedTextAndNoEntryIsOrphaned() {
        val constants = constantsOf()
        assertTrue("no string constant was found on TrainingTexts", constants.isNotEmpty())
        assertTrue("the approved table is empty", TrainingApprovedWords.ALL.isNotEmpty())
        assertEquals(emptyList<String>(), wordProblems(constants, TrainingApprovedWords.ALL))
    }

    @Test
    fun theWordCheckRefusesBrokenConstantSetsAndAcceptsTheRealOne() {
        val constants = constantsOf()
        assertEquals(emptyList<String>(), wordProblems(constants, TrainingApprovedWords.ALL))
        val missing = constants - "STOP"
        assertTrue("a table entry with no constant must be refused", wordProblems(missing, TrainingApprovedWords.ALL).any { it.contains("STOP") })
        val changed = constants + ("STOP" to "Stop now")
        assertTrue("a changed word must be refused", wordProblems(changed, TrainingApprovedWords.ALL).any { it.contains("STOP") })
        val extra = constants + ("NEW_WORD" to "A new word")
        assertTrue("an unlisted constant must be refused", wordProblems(extra, TrainingApprovedWords.ALL).any { it.contains("NEW_WORD") })
    }
}
