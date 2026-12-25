package dev.breaker.dictation.ui

import dev.breaker.dictation.ui.screen.firstrun.FirstRunWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/*
 * The credit of an offered speech model, its name and maker, on its way to the two screens that show it. The text is
 * the registry's: the mappings pass it on as it stands, and a model without one stays without one. The made-up
 * credits here hold spaces at their ends on purpose, so a mapping that trims them is seen.
 */
class SpeechModelCreditMappingTest {
    private val small = SpeechModelChoice("small", "Good", 1, 349, credit = " First model by a maker ")
    private val parakeet = SpeechModelChoice("parakeet", "Better", 2, 465, credit = "Second model (large) by another maker")
    private val uncredited = SpeechModelChoice("other", "Other", 3, 500)

    @Test
    fun `each settings row carries the credit of its own model unchanged`() {
        val rows = rowItemsOf(listOf(small, parakeet))
        assertEquals(
            listOf("small" to " First model by a maker ", "parakeet" to "Second model (large) by another maker"),
            rows.map { it.id to it.credit },
        )
    }

    @Test
    fun `each first-run model carries the credit of its own model unchanged`() {
        val models = firstRunModelsOf(listOf(small, parakeet)) { false }
        assertEquals(
            listOf("small" to " First model by a maker ", "parakeet" to "Second model (large) by another maker"),
            models.map { it.id to it.credit },
        )
    }

    @Test
    fun `a model handed in without a credit has none on either screen`() {
        assertNull("the offered model", uncredited.credit)
        assertNull("the settings row", rowItemsOf(listOf(uncredited)).single().credit)
        assertNull("the first-run model", firstRunModelsOf(listOf(uncredited)) { false }.single().credit)
    }

    @Test
    fun `the credit changes no word of the first-run button`() {
        val credited = firstRunModelsOf(listOf(small)) { false }.single()
        val plain = firstRunModelsOf(listOf(small.copy(credit = null))) { false }.single()
        assertEquals(FirstRunWords.modelButtonText(plain), FirstRunWords.modelButtonText(credited))
    }
}
