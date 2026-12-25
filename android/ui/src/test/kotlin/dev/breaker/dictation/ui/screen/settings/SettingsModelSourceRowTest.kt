package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The line in a model's settings block that says where the model comes from: the app's text as given and muted, under
 * the progress sentence while the model downloads and under the size when it is on the phone. A model that is neither
 * has none, and neither has a model whose source the app does not know.
 */
class SettingsModelSourceRowTest {
    private val onPhone = ModelRowItem(
        id = "small", label = "Good", rating = 1, sizeMb = 349, installed = true, inUse = false, line = null, source = " From here ",
    )

    /** The parts of the block of [row], in the order they are drawn. */
    private fun partsOf(row: ModelRowItem): List<Node> {
        val nodes = modelRowsBlock(listOf(row)).flatten()
        val block = nodes.singleOrNull { it.id == "settings.model.${row.id}.block" } as? Box
        return block?.children ?: throw AssertionError("no block for ${row.id} in ${nodes.map { it.id }}")
    }

    private fun idsOf(row: ModelRowItem): List<String> = partsOf(row).map { it.id.removePrefix("settings.model.small.") }

    @Test
    fun `the line of a model on the phone stands under its size`() {
        assertEquals("not in use", listOf("name", "trucks", "size", "source", "delete", "use"), idsOf(onPhone))
        assertEquals("in use", listOf("name", "trucks", "size", "source"), idsOf(onPhone.copy(inUse = true)))
    }

    @Test
    fun `the line of a model that downloads stands under the progress sentence`() {
        val running = onPhone.copy(installed = false, line = "a progress sentence")
        assertEquals("a first download", listOf("name", "trucks", "size", "download", "line", "source"), idsOf(running))
        assertEquals("a newer copy", listOf("name", "trucks", "size", "line", "source"), idsOf(running.copy(installed = true, inUse = true)))
    }

    @Test
    fun `the line is the app's text as given, in the muted text colour`() {
        assertEquals(
            Label("settings.model.small.source", " From here ", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
            partsOf(onPhone).single { it.id == "settings.model.small.source" },
        )
    }

    @Test
    fun `no answer or a blank one draws nothing and changes nothing else`() {
        for (row in listOf(onPhone, onPhone.copy(line = "a progress sentence"))) {
            val others = partsOf(row).filterNot { it.id == "settings.model.small.source" }
            for (source in listOf(null, "", "  ")) assertEquals("source ${source?.length}", others, partsOf(row.copy(source = source)))
        }
    }

    @Test
    fun `only a model that is on the phone or downloads asks the app for its line`() {
        val asked = mutableListOf<String>()
        val answer: (String) -> String? = { id -> "From $id".also { asked.add(id) } }
        assertEquals("From a", modelSourceLine("a", installed = true, downloading = false, source = answer))
        assertEquals("From b", modelSourceLine("b", installed = false, downloading = true, source = answer))
        assertNull(modelSourceLine("c", installed = false, downloading = false, source = answer))
        assertEquals(listOf("a", "b"), asked)
    }
}
