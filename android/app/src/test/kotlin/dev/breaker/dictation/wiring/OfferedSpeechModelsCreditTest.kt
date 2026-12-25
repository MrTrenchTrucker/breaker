package dev.breaker.dictation.wiring

import dev.breaker.dictation.settings.ModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The name and maker of each offered speech model reaches the row the app hands to the screens.
 *
 * The ui gives the credit a default of null, so a call that forgets it still compiles; this test is
 * what sees the credit go missing. The expected text is asked of the catalog, never typed here.
 */
internal class OfferedSpeechModelsCreditTest {

    @Test
    fun `each choice carries the credit the catalog holds for its model`() {
        val choices = offeredSpeechModels()
        assertTrue("app: no offered speech model was listed", choices.isNotEmpty())
        for (choice in choices) {
            assertEquals("app: the credit of ${choice.id}", ModelCatalog.byId(choice.id)!!.credit, choice.credit)
        }
    }

    /** Two missing credits are equal too, so the comparison above needs a credit that is really there. */
    @Test
    fun `at least one choice carries a credit`() {
        val credits = offeredSpeechModels().associate { it.id to it.credit }
        assertTrue("app: no choice carries a credit: $credits", credits.values.any { it != null })
    }
}
