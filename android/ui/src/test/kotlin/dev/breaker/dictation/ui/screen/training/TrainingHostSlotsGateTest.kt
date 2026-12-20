package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The two slots of the training page that the host fills with real views: the progress bar while the job is queued
 * or running, and the app's check once the job is done. No JVM test builds the host view, so the page tests only see
 * the empty slot boxes of the described screen. These rules read the source of the real host with comments and
 * literal text removed and spaces dropped: the training page runs the slot placement after it renders, the
 * progress bar is placed in the progress slot only while the progress is offered, and the check is placed in the
 * check slot only while the mark is offered. Each rule is shown to fire on an edited copy before it is held on the
 * real source, a harmless edit keeps every rule true, and every edit fails by name when its text is not there once.
 */

private const val HOST_FILE = "screen/training/TrainingHostView.kt"

private fun times(text: String, token: String): Int = Regex(Regex.escape(token)).findAll(text).count()

/** The named problems with the slot placement in [text]; an empty list means the host meets every rule. */
private fun slotProblemsIn(text: String): List<String> {
    val flat = withoutCommentsAndStrings(text).replace(Regex("""\s+"""), "")
    val problems = mutableListOf<String>()
    if (times(flat, "if(page==Page.TRAIN)placeTrainSlots(rendered)") != 1) {
        problems += "the training page does not place its slots after it renders"
    }
    if (times(flat, "if(state.progressOffered){progressBar.setChecking()placeInSlot(rendered,progressBar,TrainingIds.TRAIN_PROGRESS)}") != 1) {
        problems += "the progress bar is not placed in the progress slot while the progress is offered"
    }
    if (times(flat, "if(state.markOffered)placeInSlot(rendered,doneMark,TrainingIds.TRAIN_MARK)") != 1) {
        problems += "the check is not placed in the check slot while the mark is offered"
    }
    return problems
}

/** [text] with [old] replaced by [new]; fails by name when [old] is not exactly once in [text]. */
private fun replaceOnce(text: String, old: String, new: String): String {
    assertTrue("ui: training slots: the text to change is not in the source exactly once: $old", times(text, old) == 1)
    return text.replace(old, new)
}

private fun assertFires(what: String, problems: List<String>, part: String) =
    assertTrue("ui: training slots: $what must be reported with '$part', got $problems", problems.any { it.contains(part) })

/** The slot placement of the training host view, pinned as text. */
class TrainingHostSlotsGateTest {
    private val real = mainSourceOf(HOST_FILE)

    @Test
    fun `the real training host places both slots`() {
        assertEquals("ui: training slots: the real host: ", emptyList<String>(), slotProblemsIn(real))
    }

    @Test
    fun `a host that drops the slot placement is reported`() {
        assertFires(
            "the page call removed",
            slotProblemsIn(replaceOnce(real, "if (page == Page.TRAIN) placeTrainSlots(rendered)", "")),
            "does not place its slots",
        )
        assertFires(
            "the progress placement removed",
            slotProblemsIn(replaceOnce(real, "placeInSlot(rendered, progressBar, TrainingIds.TRAIN_PROGRESS)", "")),
            "progress bar is not placed",
        )
        assertFires(
            "the check placement removed",
            slotProblemsIn(replaceOnce(real, "if (state.markOffered) placeInSlot(rendered, doneMark, TrainingIds.TRAIN_MARK)", "")),
            "check is not placed",
        )
        assertFires(
            "the check placed in the wrong slot",
            slotProblemsIn(replaceOnce(real, "placeInSlot(rendered, doneMark, TrainingIds.TRAIN_MARK)", "placeInSlot(rendered, doneMark, TrainingIds.TRAIN_PROGRESS)")),
            "check is not placed",
        )
        assertFires(
            "the check placed always",
            slotProblemsIn(replaceOnce(real, "if (state.markOffered) placeInSlot(rendered, doneMark, TrainingIds.TRAIN_MARK)", "placeInSlot(rendered, doneMark, TrainingIds.TRAIN_MARK)")),
            "check is not placed",
        )
    }

    @Test
    fun `a harmless edit keeps every rule true`() {
        val spaced = replaceOnce(real, "if (state.markOffered) placeInSlot(rendered, doneMark, TrainingIds.TRAIN_MARK)", "if (state.markOffered)\n            placeInSlot(\n                rendered, doneMark, TrainingIds.TRAIN_MARK\n            )")
        assertEquals("ui: training slots: a line break must not be reported: ", emptyList<String>(), slotProblemsIn(spaced))
    }
}
