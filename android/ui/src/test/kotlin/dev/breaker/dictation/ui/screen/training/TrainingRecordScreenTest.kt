package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.BottomStripes
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TextAlign
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.screen.titleBar
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recording page as a tree: the ids of its nodes in order, and for each state the words, slot
 * and role of its labels and the controls it offers. Every state is built from [RecordState] directly.
 */
class TrainingRecordScreenTest {

    private fun state(
        phrase: Int = 1,
        stored: Int = 0,
        recording: Boolean = false,
        kept: Boolean = false,
        note: RecordNote = RecordNote.NONE,
        anyStored: Boolean = stored > 0,
        canNext: Boolean = false,
        onPhone: Int = stored,
    ): RecordState = RecordState(
        phrase = phrase, stored = stored, minimum = 10, usual = 15, most = 20, recording = recording,
        kept = kept, note = note, anyStored = anyStored, canNext = canNext,
        onPhone = onPhone, minSeconds = 0.5f, maxSeconds = 3f,
    )

    private fun screen(s: RecordState): Screen = TrainingRecordScreen().render(s)

    private fun tree(s: RecordState): List<Node> = screen(s).nodes.flatMap { it.flatten() }

    private fun nodeOf(s: RecordState, id: String): Node? = tree(s).firstOrNull { it.id == id }

    private fun labelOf(s: RecordState, id: String): Label =
        nodeOf(s, id) as? Label ?: throw AssertionError("no label $id in ${tree(s).map { it.id }}")

    private fun actionOf(s: RecordState, id: String): Action =
        nodeOf(s, id) as? Action ?: throw AssertionError("no action $id in ${tree(s).map { it.id }}")

    private fun childIds(s: RecordState, id: String): List<String> =
        (nodeOf(s, id) as? Box ?: throw AssertionError("no box $id")).children.map { it.id }

    private fun topIds(s: RecordState): List<String> = screen(s).nodes.map { it.id }

    private fun assertLabel(
        s: RecordState,
        id: String,
        text: String,
        role: TypeRole,
        color: PaletteSlot,
        align: TextAlign = TextAlign.START,
        caps: Boolean = false,
    ) {
        val label = labelOf(s, id)
        assertEquals("text of $id", text, label.text)
        assertEquals("role of $id", role, label.role)
        assertEquals("colour of $id", color, label.color)
        assertEquals("alignment of $id", align, label.align)
        assertEquals("capitals of $id", caps, label.caps)
    }

    private fun assertAction(
        s: RecordState,
        id: String,
        text: String,
        kit: KitLook,
        emphasis: Emphasis,
        intent: String,
        description: String?,
    ) {
        val action = actionOf(s, id)
        assertEquals("text of $id", text, action.text)
        assertEquals("look of $id", kit, action.kit)
        assertEquals("emphasis of $id", emphasis, action.emphasis)
        assertEquals("intent of $id", ScreenIntent.Setup(intent), action.intent)
        assertEquals("description of $id", description, action.description)
    }

    @Test
    fun idlePageWithNothingStoredHasTheApprovedNodeOrder() {
        val expected = listOf(
            "training.record.titlebar", "training.record.rule", "training.record.gap.head",
            "training.record.text", "training.record.gap.mic", "training.record.mic",
            "training.record.gap.word", "training.record.words", "training.record.gap.buttons",
            "training.record.buttons", "training.record.empty", "training.record.stripe",
        )
        assertEquals(expected, topIds(state()))
        assertEquals(
            listOf(
                "training.record.heading", "training.record.phraseof", "training.record.say",
                "training.record.phrase", "training.record.count", "training.record.extra",
                "training.record.surroundings",
            ),
            childIds(state(), "training.record.text"),
        )
    }

    @Test
    fun theTitleBarHasTheSharedShapeAndThePageEndsWithPlainStripes() {
        assertEquals(titleBar(TrainingIds.RECORD_SCREEN, TrainingTexts.TITLE), screen(state()).nodes.take(2))
        for (s in listOf(state(), state(stored = 3, anyStored = true), state(recording = true, stored = 3))) {
            assertEquals(BottomStripes(TrainingIds.RECORD_STRIPE, plain = true), screen(s).nodes.last())
        }
    }

    @Test
    fun micSlotIsOneEmptyBoxWithTheMicId() {
        val s = state(stored = 3, anyStored = true)
        assertEquals(1, tree(s).count { it.id == TrainingIds.RECORD_MIC })
        assertEquals(Box(id = TrainingIds.RECORD_MIC), nodeOf(s, TrainingIds.RECORD_MIC))
    }

    @Test
    fun idleWithNothingStoredShowsPhraseOneAndNoDeleteControls() {
        val s = state()
        assertLabel(s, "training.record.heading", TrainingTexts.RECORD_HEADING, TypeRole.DISPLAY, PaletteSlot.TEXT_MUTED, caps = true)
        assertLabel(s, "training.record.phraseof", TrainingTexts.PHRASE_1_OF_2, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
        assertLabel(s, "training.record.say", TrainingTexts.SAY_THIS_PHRASE, TypeRole.BODY, PaletteSlot.TEXT_MUTED, TextAlign.CENTER)
        assertLabel(s, "training.record.phrase", TrainingTexts.PHRASE_1, TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER, caps = true)
        assertLabel(s, "training.record.surroundings", TrainingTexts.SURROUNDINGS, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
        assertLabel(s, "training.record.count", TrainingTexts.progressLine(0, 15, 20), TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER)
        assertEquals(TrainingTexts.progressDescription(0, 15, 20), labelOf(s, "training.record.count").description)
        assertLabel(s, "training.record.extra", TrainingTexts.extraLine(0, 10) ?: "", TypeRole.BODY, PaletteSlot.TEXT_MUTED, TextAlign.CENTER)
        assertLabel(s, "training.record.micword", TrainingTexts.RECORD, TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER, caps = true)
        assertLabel(s, "training.record.limit", "Say it in 0.5 to 3 seconds", TypeRole.BODY, PaletteSlot.TEXT_MUTED, TextAlign.CENTER)
        assertEquals(listOf("training.record.micword", "training.record.limit"), childIds(s, "training.record.words"))
        assertEquals(emptyList<String>(), childIds(s, "training.record.buttons"))
        assertLabel(s, "training.record.empty", TrainingTexts.NOTHING_YET, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
        assertNull(nodeOf(s, "training.record.leave"))
        assertNull(nodeOf(s, "training.record.recording"))
    }

    @Test
    fun threeStoredShowsTheCountTheExtraLineAndTheDeleteControls() {
        val s = state(stored = 3, anyStored = true)
        assertLabel(s, "training.record.count", TrainingTexts.progressLine(3, 15, 20), TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER)
        assertEquals(TrainingTexts.progressDescription(3, 15, 20), labelOf(s, "training.record.count").description)
        assertLabel(s, "training.record.extra", TrainingTexts.extraLine(3, 10) ?: "", TypeRole.BODY, PaletteSlot.TEXT_MUTED, TextAlign.CENTER)
        assertEquals(listOf("training.record.deletelast"), childIds(s, "training.record.buttons"))
        assertLabel(s, "training.record.leave", TrainingTexts.STAY_NOTE, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
        assertNull(nodeOf(s, "training.record.empty"))
        assertAction(s, "training.record.deletelast", TrainingTexts.DELETE_LAST, KitLook.DANGER, Emphasis.DESTRUCTIVE,
            TrainingActions.DELETE_LAST, TrainingTexts.DELETE_LAST_LABEL)
        assertNull(nodeOf(s, "training.record.next"))
    }

    @Test
    fun tenStoredOffersNextPhraseAndDropsTheExtraLine() {
        val s = state(stored = 10, anyStored = true, canNext = true)
        assertNull(nodeOf(s, "training.record.extra"))
        assertEquals(
            listOf("training.record.deletelast", "training.record.next"),
            childIds(s, "training.record.buttons"),
        )
        assertAction(s, "training.record.next", TrainingTexts.NEXT_PHRASE, KitLook.RAISED, Emphasis.PRIMARY,
            TrainingActions.NEXT, null)
    }

    @Test
    fun fifteenStoredShowsTheAddMoreLine() {
        val s = state(stored = 15, anyStored = true, canNext = true)
        assertLabel(s, "training.record.count", TrainingTexts.progressLine(15, 15, 20), TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER)
        assertEquals(TrainingTexts.progressDescription(15, 15, 20), labelOf(s, "training.record.count").description)
        assertNull(nodeOf(s, "training.record.extra"))
    }

    @Test
    fun twentyStoredSaysThatIsTheMost() {
        val s = state(stored = 20, anyStored = true, canNext = true)
        assertLabel(s, "training.record.count", "20 recorded. That is the most.", TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER)
        assertEquals(TrainingTexts.progressDescription(20, 15, 20), labelOf(s, "training.record.count").description)
    }

    @Test
    fun secondPhraseShowsDoneRecordingInPlaceOfNextPhrase() {
        val s = state(phrase = 2, stored = 10, anyStored = true, canNext = true)
        assertLabel(s, "training.record.phraseof", TrainingTexts.PHRASE_2_OF_2, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
        assertLabel(s, "training.record.phrase", TrainingTexts.PHRASE_2, TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER, caps = true)
        assertAction(s, "training.record.next", TrainingTexts.DONE_RECORDING, KitLook.RAISED, Emphasis.PRIMARY,
            TrainingActions.NEXT, null)
    }

    @Test
    fun recordingShowsStopAndTheRecordingLineAndNoControls() {
        val s = state(stored = 3, anyStored = true, recording = true)
        assertLabel(s, "training.record.micword", TrainingTexts.STOP, TypeRole.DISPLAY, PaletteSlot.TEXT, TextAlign.CENTER, caps = true)
        assertLabel(s, "training.record.recording", TrainingTexts.RECORDING_LINE, TypeRole.BODY, PaletteSlot.TEXT_MUTED, TextAlign.CENTER)
        assertEquals(
            listOf("training.record.micword", "training.record.limit", "training.record.recording"),
            childIds(s, "training.record.words"),
        )
        assertEquals(emptyList<String>(), childIds(s, "training.record.buttons"))
    }

    @Test
    fun keptShowsKeepBeforeTheDeleteControls() {
        val s = state(stored = 3, anyStored = true, kept = true)
        assertAction(s, "training.record.keep", TrainingTexts.KEEP, KitLook.RAISED, Emphasis.PRIMARY,
            TrainingActions.KEEP, TrainingTexts.KEEP_LABEL)
        assertEquals(
            listOf("training.record.keep", "training.record.deletelast"),
            childIds(s, "training.record.buttons"),
        )
        assertTrue(actionOf(s, "training.record.keep").enabled)
    }

    @Test
    fun theRecordPageOffersNoDeleteAllAndNoConfirmInAnyCatalogueState() {
        var walked = 0
        for (s in allRecordStates()) {
            for (node in screen(s).nodes.flatMap { it.flatten() }) {
                walked++
                assertFalse("delete-all node id in $s: ${node.id}", node.id.contains("deleteall"))
                assertFalse("confirm node id in $s: ${node.id}", node.id.startsWith("training.record.confirm"))
                val words = when (node) {
                    is Action -> node.text
                    is Label -> node.text
                    else -> null
                }
                assertFalse("delete-all words in $s", words == "Delete all recordings")
            }
        }
        assertTrue("no record node was walked", walked > 0)
    }

    @Test
    fun recordingsOnlyOnTheServerShowTheSentLineAndNoDeleteLast() {
        val s = state(stored = 12, anyStored = true, canNext = true, onPhone = 0)
        assertLabel(s, "training.record.note", TrainingTexts.SENT_TO_SERVER, TypeRole.BODY, PaletteSlot.TEXT)
        assertNull(nodeOf(s, "training.record.deletelast"))
        assertEquals(listOf("training.record.next"), childIds(s, "training.record.buttons"))
    }

    @Test
    fun recordingsOnThePhoneShowDeleteLastAndNoSentLine() {
        val s = state(stored = 12, anyStored = true, canNext = true, onPhone = 2)
        assertNull(nodeOf(s, "training.record.note"))
        assertEquals(listOf("training.record.deletelast", "training.record.next"), childIds(s, "training.record.buttons"))
    }

    @Test
    fun aTakeNoteWinsOverTheSentLine() {
        val s = state(stored = 12, anyStored = true, note = RecordNote.TOO_SHORT, onPhone = 0)
        assertLabel(s, "training.record.note", TrainingTexts.TOO_SHORT, TypeRole.BODY, PaletteSlot.DANGER)
    }

    @Test
    fun theTakeLimitIsSaidInPlainWordsFromTheSecondsGiven() {
        assertEquals("Say it in 0.5 to 3 seconds", TrainingTexts.limitLine(0.5f, 3f))
        assertEquals("Say it in 1 to 2 seconds", TrainingTexts.limitLine(1f, 2f))
        assertNull(TrainingTexts.limitLine(TrainingControl.NO_LIMIT_SECONDS, TrainingControl.NO_LIMIT_SECONDS))
    }
}
