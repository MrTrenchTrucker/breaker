package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The row of a model whose copy on the phone cannot be used: it offers the download, and it neither offers to delete or
 * to use the copy nor calls it ready. Once the model is ready again the row is the ordinary one.
 */
class SettingsModelNotReadyRowTest {
    private val ready = ModelRowItem(id = "small", label = "Good", rating = 1, sizeMb = 349, installed = true, inUse = false, line = null)

    /** The buttons and the ready word of the block of [row], in the order they are drawn. */
    private fun offers(row: ModelRowItem): List<String> =
        modelRowsBlock(listOf(row)).flatten().map { it.id.removePrefix("settings.model.small.") }.filter { it in setOf("ready", "download", "delete", "use") }

    @Test
    fun `a model that is not ready shows its download and nothing else, in use or not`() {
        assertEquals("not in use", listOf("download"), offers(ready.copy(installed = false)))
        assertEquals("in use", listOf("download"), offers(ready.copy(installed = false, inUse = true)))
    }

    @Test
    fun `a model that is ready again has its ordinary row`() {
        assertEquals("not in use", listOf("delete", "use"), offers(ready))
        assertEquals("in use", listOf("ready"), offers(ready.copy(inUse = true)))
    }
}
