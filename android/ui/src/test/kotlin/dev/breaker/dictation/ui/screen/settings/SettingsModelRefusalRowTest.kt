package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The app's sentence in the row of a model that was not downloaded: a refusal, or the ask on mobile data. */
class SettingsModelRefusalRowTest {
    private val ask = "You are on mobile data. Tap Download again to use 489 MB."
    private val small = ModelRowItem(
        id = "small", label = "Good", rating = 1, sizeMb = 349, installed = false, inUse = false, line = null,
        credit = "First model by a maker", refusal = ask,
    )
    private val parakeet = small.copy(id = "parakeet", refusal = null)

    private fun nodes(vararg rows: ModelRowItem): List<Node> = modelRowsBlock(rows.toList()).flatten()

    private fun idsOf(id: String, row: ModelRowItem): List<String> =
        nodes(row).map { it.id }.filter { it.startsWith("settings.model.$id.") }.map { it.removePrefix("settings.model.$id.") }

    @Test
    fun `the sentence stands right above Download, and the credit stays directly under the name`() {
        val ids = idsOf("small", small)
        assertEquals("the parts of the row, in order", listOf("block", "name", "label", "credit", "trucks", "size", "refusal", "download"), ids)
    }

    @Test
    fun `the sentence is the app's as given, in the danger colour, and only in its own row`() {
        val found = nodes(small, parakeet).filter { it.id.endsWith(".refusal") }
        assertEquals("the rows with a sentence", listOf("settings.model.small.refusal"), found.map { it.id })
        val label = found.single() as Label
        assertEquals("the words", ask, label.text)
        assertEquals("the colour", PaletteSlot.DANGER, label.color)
    }

    @Test
    fun `no sentence or a blank one draws nothing and changes nothing else`() {
        val without = idsOf("small", small.copy(refusal = null))
        assertEquals("a blank sentence", without, idsOf("small", small.copy(refusal = "  ")))
        assertEquals("the sentence is the only difference", without, idsOf("small", small) - "refusal")
    }

    @Test
    fun `a model that is on the phone has no sentence, because its row has no Download`() {
        val asked = mutableListOf<String>()
        val app: (String) -> String? = { id -> asked.add(id); ask }
        assertNull("on the phone", modelRefusalLine("small", installed = true, refusal = app))
        assertEquals("not on the phone", ask, modelRefusalLine("small", installed = false, refusal = app))
        assertEquals("the model the app is asked about", listOf("small"), asked)
    }

    @Test
    fun `a view that draws no model rows takes the reader and does not use it`() {
        val bare = object : DownloadControl {
            override fun refresh() = error("a redraw")
            override fun focusDownload(): Boolean = false
        }
        bare.showModelRefusal { error("the reader was used for $it") }
    }
}
