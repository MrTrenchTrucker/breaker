package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The credit line of a speech model in the settings section: the model's name and maker, directly under its name row,
 * as given and muted. A model with no credit, or a blank one, has no such line, and the credit changes no other part
 * of the block.
 */
class SettingsModelCreditRowTest {
    private val small = ModelRowItem(
        id = "small", label = "Good", rating = 1, sizeMb = 349, installed = false, inUse = false, line = null,
        credit = " First model by a maker ",
    )

    private val parakeet = ModelRowItem(
        id = "parakeet", label = "Better", rating = 2, sizeMb = 465, installed = true, inUse = true, line = null,
        credit = "Second model (large) by another maker",
    )

    /** The parts of the block of the model [id], in the order they are drawn. */
    private fun partsOf(id: String, vararg rows: ModelRowItem): List<Node> {
        val nodes = modelRowsBlock(rows.toList()).flatten()
        val block = nodes.singleOrNull { it.id == "settings.model.$id.block" } as? Box
        return block?.children ?: throw AssertionError("no block for $id in ${nodes.map { it.id }}")
    }

    @Test
    fun `the credit stands directly under the name row and above the trucks`() {
        assertEquals(
            listOf("name", "credit", "trucks", "size", "download").map { "settings.model.small.$it" },
            partsOf("small", small, parakeet).map { it.id },
        )
        assertEquals(
            listOf("name", "credit", "trucks", "size").map { "settings.model.parakeet.$it" },
            partsOf("parakeet", small, parakeet).map { it.id },
        )
    }

    @Test
    fun `each credit line holds its own model's credit as given, in the muted text colour`() {
        assertEquals(
            Label("settings.model.small.credit", " First model by a maker ", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
            partsOf("small", small, parakeet).single { it.id == "settings.model.small.credit" },
        )
        assertEquals(
            Label("settings.model.parakeet.credit", "Second model (large) by another maker", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
            partsOf("parakeet", small, parakeet).single { it.id == "settings.model.parakeet.credit" },
        )
    }

    @Test
    fun `a model with no credit or a blank one has no credit line`() {
        for (credit in listOf(null, "", "   ")) {
            assertEquals(
                "the block of a model whose credit is ${credit?.let { "'$it'" }}",
                listOf("name", "trucks", "size", "download").map { "settings.model.small.$it" },
                partsOf("small", small.copy(credit = credit)).map { it.id },
            )
        }
    }

    /** The lines the app puts under a model: none, the start of a download, its progress, its check, and its failure. */
    private val lines = listOf(
        null, "Downloading the model (349 MB)...", "Downloading the model: 12 of 349 MB.", "Checking the model.", "Could not download the model.",
    )

    @Test
    fun `a row in any state and with any line holds its credit directly under the name row`() {
        for (installed in listOf(false, true)) for (inUse in listOf(false, true)) for (line in lines) {
            val state = "installed $installed, in use $inUse, line $line"
            val parts = partsOf("small", small.copy(installed = installed, inUse = inUse, line = line))
            assertEquals(state, listOf("settings.model.small.name", "settings.model.small.credit"), parts.take(2).map { it.id })
            assertEquals("$state, the credit", " First model by a maker ", (parts[1] as Label).text)
            assertEquals("$state, the line", line, (parts.singleOrNull { it.id == "settings.model.small.line" } as? Label)?.text)
        }
    }

    @Test
    fun `the credit changes no other part of the block`() {
        for (row in listOf(small, small.copy(installed = true, line = "a progress sentence"), parakeet)) {
            val credited = partsOf(row.id, row)
            assertEquals(
                "the block of ${row.id} without its credit line",
                partsOf(row.id, row.copy(credit = null)),
                credited.filterNot { it.id == "settings.model.${row.id}.credit" },
            )
        }
    }
}
