package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The line of a take that failed on Home. It names the tile only while a recording is kept and the tile offers it;
 * the reason stands alone in every other case. The sentence is written out here, so a changed word is seen.
 */
class HomeFailedTakeLineTest {

    private val reason = "The server is not taking work right now."

    private fun lineOf(line: String?, kept: Boolean, offered: Boolean): String? =
        HomeScreen().render(HomeState(line = line, recordingKept = kept, tileOffers = offered))
            .nodes.flatMap { it.flatten() }.filterIsInstance<Label>().firstOrNull { it.id == HomeNodeIds.LINE }?.text

    @Test
    fun `a kept recording that the tile offers is named after the reason`() =
        assertEquals("$reason Tap the tile to send your last recording again.", lineOf(reason, kept = true, offered = true))

    @Test
    fun `with no recording kept the reason stands alone`() =
        assertEquals("home: a sent or wiped recording", reason, lineOf(reason, kept = false, offered = true))

    @Test
    fun `with no tile that offers it the reason stands alone`() {
        assertEquals("home: no tile on the screen, or a busy one", reason, lineOf(reason, kept = true, offered = false))
        assertEquals("home: neither", reason, lineOf(reason, kept = false, offered = false))
    }

    @Test
    fun `without a line nothing is said about the tile`() =
        assertEquals(null, lineOf(null, kept = true, offered = true))

    /** No JVM test can build the view, so its three steps are read from its source. */
    @Test
    fun `the view asks the question at every drawing and drops it with the line`() {
        val code = withoutCommentsAndStrings(mainSourceOf("render/HomeHostView.kt")).replace(Regex("""\s+"""), "")
        val steps = mapOf(
            "the question is not asked at a drawing" to "tileOffers=tileOffers(),",
            "another line keeps the question" to "set(value){field=valuetileOffers={false}}",
            "a failed take is not kept and drawn" to
                "overridefunshowFailedTake(reason:String,tileOffers:()->Boolean){line=reasonthis.tileOffers=tileOffersdraw(merged(drawn))}",
        )
        for ((problem, step) in steps) assertTrue("ui: home: $problem", code.contains(step))
    }
}
