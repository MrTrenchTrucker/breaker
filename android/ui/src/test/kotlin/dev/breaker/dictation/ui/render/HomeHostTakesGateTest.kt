package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The Home view reads the counts of takes and the kept recording on every drawing. No JVM test can
 * build the view, so the rules read its source and the entry's with comments and literal text removed.
 * Each rule holds on the real file and fires on an edited copy, and an edit fails by name when its text
 * is not there exactly once.
 */

private const val HOST_FILE = "render/HomeHostView.kt"
private const val ENTRY_FILE = "HomeEntry.kt"

/** The parts the host must hold, each with the problem its absence is reported as. */
private val HOST_PARTS = listOf(
    "waitingTakes=waitingTakes()," to "the waiting takes are not read on a drawing",
    "refusedTakes=refusedTakes()," to "the refused takes are not read on a drawing",
    "recordingKept=recordingKept()," to "the kept recording is not read on a drawing",
    "privatevalserverAddress:()->String,privatevalwaitingTakes:()->Int,privatevalrefusedTakes:()->Int,privatevalrecordingKept:()->Boolean," to
        "the host does not take the answers about takes in order",
)

/** The parts the entry must hold, each with the problem its absence is reported as. */
private val ENTRY_PARTS = listOf(
    "serverAddress:()->String,waitingTakes:()->Int,refusedTakes:()->Int,recordingKept:()->Boolean,):" to
        "the entry does not take the answers about takes last and in order",
    "serverAddress,waitingTakes,refusedTakes,recordingKept,ScreenRenderer(context)," to
        "the entry does not hand the answers about takes on in order",
)

private fun flat(text: String): String = withoutCommentsAndStrings(text).replace(Regex("""\s+"""), "")

private fun problemsIn(text: String, parts: List<Pair<String, String>>): List<String> {
    val code = flat(text)
    return parts.filterNot { (part, _) -> code.contains(part) }.map { (_, problem) -> problem }
}

/** [text] with [from] replaced by [new]; fails by name when [from] is not exactly once in [text]. */
private fun replaceOnce(text: String, from: String, new: String): String {
    assertEquals("ui: home takes: the text to change must be in the source exactly once: $from", 1, Regex(Regex.escape(from)).findAll(text).count())
    return text.replace(from, new)
}

/** The Home view's reading of the takes, pinned as text. */
class HomeHostTakesGateTest {
    private val host = mainSourceOf(HOST_FILE)
    private val entry = mainSourceOf(ENTRY_FILE)

    private fun assertHostFires(from: String, new: String, problem: String) =
        assertTrue("ui: home takes: '$new' must be reported with '$problem'", problem in problemsIn(replaceOnce(host, from, new), HOST_PARTS))

    @Test
    fun `the real host and the real entry hold every rule`() {
        assertEquals("ui: home takes: the real host", emptyList<String>(), problemsIn(host, HOST_PARTS))
        assertEquals("ui: home takes: the real entry", emptyList<String>(), problemsIn(entry, ENTRY_PARTS))
    }

    @Test
    fun `a count or a recording that is not read on a drawing is reported`() {
        assertHostFires("waitingTakes = waitingTakes(),", "waitingTakes = 0,", "the waiting takes are not read on a drawing")
        assertHostFires("refusedTakes = refusedTakes(),", "refusedTakes = waitingTakes(),", "the refused takes are not read on a drawing")
        assertHostFires("recordingKept = recordingKept(),", "recordingKept = false,", "the kept recording is not read on a drawing")
    }

    @Test
    fun `an entry that swaps the waiting and the refused count is reported`() {
        val swapped = replaceOnce(entry, "        waitingTakes,\n        refusedTakes,\n", "        refusedTakes,\n        waitingTakes,\n")
        assertEquals(listOf("the entry does not hand the answers about takes on in order"), problemsIn(swapped, ENTRY_PARTS))
        val declared = replaceOnce(entry, "    waitingTakes: () -> Int,\n    refusedTakes: () -> Int,\n", "    refusedTakes: () -> Int,\n    waitingTakes: () -> Int,\n")
        assertEquals(listOf("the entry does not take the answers about takes last and in order"), problemsIn(declared, ENTRY_PARTS))
    }
}
