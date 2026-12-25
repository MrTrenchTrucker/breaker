package dev.breaker.dictation.settings

import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The credit of a model, its name and maker, reaches the settings projection unchanged.
 *
 * Every expected text is asked of the registry's own constants and never typed here: this file
 * pins that the projection passes the text on, not what the text says.
 */
class ModelCatalogCreditTest {

    /** Every model the screens offer has a credit to show. */
    @Test
    fun `every offered model carries a credit that is not blank`() {
        val offered = ModelCatalog.offered()
        assertTrue("no model is offered, so no credit was checked", offered.isNotEmpty())
        for (info in offered) {
            assertNotNull("the offered model ${info.id} has no credit", info.credit)
            assertTrue("the credit of the offered model ${info.id} is blank", info.credit!!.isNotBlank())
        }
    }

    /** The two offered models carry the registry's own text. */
    @Test
    fun `small and parakeet carry the credit of their registry entry unchanged`() {
        assertEquals("the credit of small", ModelRegistry.SMALL.credit, ModelCatalog.byId("small")!!.credit)
        assertEquals("the credit of parakeet", ModelRegistry.PARAKEET.credit, ModelCatalog.byId("parakeet")!!.credit)
    }

    /** A model with no credit in the registry gets none here: no empty text and no other word in its place. */
    @Test
    fun `tiny carries the credit of its registry entry and nothing in its place`() {
        assertEquals("the credit of tiny", ModelRegistry.TINY.credit, ModelCatalog.byId("tiny")!!.credit)
    }
}
