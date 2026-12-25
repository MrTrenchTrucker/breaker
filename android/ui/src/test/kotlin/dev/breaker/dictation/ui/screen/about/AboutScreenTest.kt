package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About screen before the app has handed in any fact, checked on its rendered tree.
 *
 * It shows what Breaker is, the privacy line, the setup card with nothing but its title, the
 * credits, four buttons and the convoy line. The sentences are the project owner's words, so
 * they are written out here again.
 */
class AboutScreenTest {

    private val screen = AboutScreen()

    @Test
    fun `the screen renders with the correct title`() {
        val rendered = screen.render()
        assertEquals("About", rendered.title)
        assertEquals(AboutNodeIds.SCREEN, rendered.id)
    }

    @Test
    fun `the screen shows the written parts and no notices line by default`() {
        val rendered = screen.render()
        val intro = nodeOf<LinkedText>(rendered, "about.part.intro")
        assertEquals("Breaker is a self-hosted voice-to-text transcription service built by MrTrenchTrucker, a professional driver with 19 years on the road, to take the pain out of typing for traveling professionals and everyone else.", intro.text)
        val bodyLabels = everyNode(rendered).filterIsInstance<Label>().filter { it.role == TypeRole.BODY }
        assertEquals(
            listOf(
                "Privacy",
                "Your History on the server is sealed with your own key. The server cannot read it.",
                "Your setup",
                "Credits",
                "Speech to text: Parakeet TDT 0.6B v3 by NVIDIA and Zipformer by k2-fsa, run by sherpa-onnx; the speech service on your server; voice control by the sherpa-onnx keyword spotter.",
                "🚛 🚛 🚛 🚛 🚛 🚛",
            ),
            bodyLabels.map { it.text },
        )
    }

    @Test
    fun `the screen has the correct node ids`() {
        val rendered = screen.render()
        val ids = rendered.nodes.flatMap { it.flatten() }.map { it.id }
        assertTrue(ids.contains(AboutNodeIds.BACKGROUND))
        assertTrue(ids.contains(AboutNodeIds.TITLE))
        assertTrue(ids.contains("about.part.intro"))
        assertTrue(ids.contains("about.part.privacy"))
    }

    @Test
    fun `the screen has the four buttons of the page and no updater row`() {
        val rendered = screen.render()
        assertEquals(
            listOf("about.button.source-code", "about.button.report-problem", "about.button.share-and-star", "about.button.licenses"),
            everyNode(rendered).filterIsInstance<Action>().map { it.id },
        )
        assertEquals(emptyList<Action>(), updaterRows(rendered))
    }

    @Test
    fun `the screen has no version line`() {
        val rendered = screen.render()
        val labels = everyNode(rendered).filterIsInstance<Label>()
        // The credits name a model by its version ("0.6B v3"); every other text must be free of version words.
        assertEquals(1, labels.count { it.id == "about.part.credits" })
        val texts = labels.filter { it.id != "about.part.credits" }.map { it.text }
        assertTrue(texts.none { it.contains("version", ignoreCase = true) })
        assertTrue(texts.none { it.contains("v\\d".toRegex()) })
        assertTrue(labels.none { it.id.startsWith("about.notices") })
    }
}
