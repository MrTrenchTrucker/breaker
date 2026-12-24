package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About screen, checked on its rendered tree.
 *
 * The screen shows exactly two lines: what Breaker does and the license.
 * No version line unless one already exists on main.
 *
 * The screen is static: it has no actions, no intents, and no state. It is
 * described as nodes and nothing else, so the test reads the tree it renders.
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
        val labels = rendered.nodes.filterIsInstance<dev.breaker.dictation.ui.screen.Label>()
        val bodyLabels = labels.filter { it.role == TypeRole.BODY }
        assertEquals(6, bodyLabels.size)
        assertEquals("Breaker is a self-hosted voice-to-text transcription service built by a trucker with 19 years of driving experience, to take the pain out of typing for traveling professionals and everyone else.", bodyLabels[0].text)
        assertEquals("Your History on the server is sealed with your own key. The server cannot read it.", bodyLabels[1].text)
        assertEquals("Breaker turns speech into text with Whisper, Parakeet and sherpa-onnx. It is open source under the Apache License 2.0.", bodyLabels[2].text)
        assertEquals("Like Breaker? Share it, and leave a star on GitHub.", bodyLabels[3].text)
        assertEquals("github.com/MrTrenchTrucker/breaker", bodyLabels[4].text)
        assertEquals("🚛 🚛 🚛 🚛 🚛 🚛", bodyLabels[5].text)
    }

    @Test
    fun `the screen has the correct node ids`() {
        val rendered = screen.render()
        val ids = rendered.nodes.flatMap { it.flatten() }.map { it.id }
        assertTrue(ids.contains(AboutNodeIds.BACKGROUND))
        assertTrue(ids.contains(AboutNodeIds.TITLE))
        assertTrue(ids.contains(AboutNodeIds.LINE_1))
        assertTrue(ids.contains(AboutNodeIds.LINE_2))
    }

    @Test
    fun `the screen has no actions`() {
        val rendered = screen.render()
        val actions = rendered.nodes.filterIsInstance<dev.breaker.dictation.ui.screen.Action>()
        assertEquals(0, actions.size)
    }

    @Test
    fun `the screen has no version line`() {
        val rendered = screen.render()
        val labels = rendered.nodes.filterIsInstance<dev.breaker.dictation.ui.screen.Label>()
        val texts = labels.filter { it.id != AboutNodeIds.NOTICES }.map { it.text }
        assertTrue(texts.none { it.contains("version", ignoreCase = true) })
        assertTrue(texts.none { it.contains("v\\d".toRegex()) })
        assertTrue(labels.none { it.id == AboutNodeIds.NOTICES })
    }
}
