package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The model download page's later button, pinned as text, because no JVM test can build the view.
 *
 * The later button (issue #718) is drawn under the download page only when the shown state offers it
 * and the download phase is not one the page is busy with: never while the model is being checked,
 * and never once it is ready. The rule reads the code of the real file, with comments and string
 * literals removed, and is shown to fire on edited copies of that file, each edit made by a helper
 * that first proves the text it changes is present exactly once, so a sample cannot pass by changing
 * nothing.
 */

private const val DOWNLOAD_PAGE_SOURCE = "render/FirstRunDownloadPage.kt"

/** The code of [text] with comments and literals removed and whitespace flattened. */
private fun flatCode(text: String): String = shaped(withoutCommentsAndStrings(text))

/** [text] with its one occurrence of [old] replaced by [new]; fails unless [old] is present exactly once. */
private fun editOnce(text: String, old: String, new: String): String {
    assertEquals("the text to change is not present exactly once: $old", 1, text.split(old).size - 1)
    return text.replace(old, new)
}

/** Asserts that one of [problems] names [reason], so the edited sample is shown to fire. */
private fun assertFires(what: String, problems: List<String>, reason: String) {
    assertTrue("$what: nothing fired, expected '$reason' in $problems", problems.any { it.contains(reason) })
}

/** The later button is drawn only outside the checking and ready phases. */
private fun laterPhaseProblemsIn(text: String): List<String> {
    val code = flatCode(text)
    val problems = mutableListOf<String>()
    if (!code.contains("shown.laterOffered")) problems.add("the later button is not offered by the shown state")
    if (!code.contains("laterButton()")) problems.add("the later button is not drawn")
    if (!code.contains("phase != DownloadPhase.CHECKING")) problems.add("the later button is drawn while the model is checked")
    if (!code.contains("phase != DownloadPhase.READY")) problems.add("the later button is drawn while the model is ready")
    return problems
}

/** The download page's later button, pinned as text: the phase guard on the real file, and edited copies that must fail. */
class FirstRunDownloadPageRulesTest {
    private val page: String = mainSourceOf(DOWNLOAD_PAGE_SOURCE)

    @Test
    fun `the later button is drawn only outside the checking and ready phases`() {
        assertEquals("the real download page", emptyList<String>(), laterPhaseProblemsIn(page))
        assertFires(
            "the checking phase not excluded",
            laterPhaseProblemsIn(editOnce(page, "phase != DownloadPhase.CHECKING && ", "")),
            "drawn while the model is checked",
        )
        assertFires(
            "the ready phase not excluded",
            laterPhaseProblemsIn(editOnce(page, " && phase != DownloadPhase.READY", "")),
            "drawn while the model is ready",
        )
        assertFires(
            "the whole phase guard removed",
            laterPhaseProblemsIn(editOnce(page, " && phase != DownloadPhase.CHECKING && phase != DownloadPhase.READY", "")),
            "drawn while the model is checked",
        )
        assertEquals(
            "a comment inside the guard changes nothing",
            emptyList<String>(),
            laterPhaseProblemsIn(editOnce(page, "phase != DownloadPhase.CHECKING", "phase != DownloadPhase.CHECKING /* not while checked */")),
        )
    }
}