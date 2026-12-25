package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The version line of the About screen, checked on its rendered tree.
 *
 * The app passes the installed version name and code in. The setup card shows one muted body line,
 * "App version: <name> (<code>)", under its title and before the server's rows and the admin rows. It
 * draws nothing when either fact is missing or when the name is blank, so the text never reads a blank
 * or null.
 */
class AboutVersionLineTest {

    private fun versionLabels(screen: AboutScreen): List<Label> =
        everyNode(screen.render()).filterIsInstance<Label>().filter { it.id == "about.setup.app-version" }

    @Test
    fun `the version line reads the name and the code in brackets`() {
        val label = versionLabels(AboutScreen(versionName = "0.1.0-debug-29a", versionCode = 29L)).single()
        assertEquals("App version: 0.1.0-debug-29a (29)", label.text)
        assertEquals(TypeRole.BODY, label.role)
        assertEquals(PaletteSlot.TEXT_MUTED, label.color)
    }

    @Test
    fun `the version line comes first under the title of the card and before the admin rows`() {
        val state = AboutState(admin = true, updateAvailable = true, installReady = true)
        val screen = AboutScreen(listOf("Notice one: test text only."), "0.1.0-debug-29a", 29L)
        screen.server = AboutServer("host", true, "1.0.0")
        val ids = nodeOf<Box>(screen.render(state), "about.part.setup").children.map { it.id }
        assertEquals("the version line must come right after the title", listOf("about.setup.title", "about.setup.app-version"), ids.take(2))
        assertTrue("the version line must come before the check row", ids.indexOf("about.setup.app-version") < ids.indexOf(AboutNodeIds.CHECK))
        assertTrue("the version line must come before the install row", ids.indexOf("about.setup.app-version") < ids.indexOf(AboutNodeIds.INSTALL))
    }

    @Test
    fun `a missing name or a missing code draws no version line`() {
        assertEquals(emptyList<Label>(), versionLabels(AboutScreen()))
        assertEquals(emptyList<Label>(), versionLabels(AboutScreen(versionName = "0.1.0-debug-29a", versionCode = null)))
        assertEquals(emptyList<Label>(), versionLabels(AboutScreen(versionName = null, versionCode = 29L)))
    }

    @Test
    fun `a blank name draws no version line and no label shows the word null`() {
        assertEquals(emptyList<Label>(), versionLabels(AboutScreen(versionName = "", versionCode = 29L)))
        assertEquals(emptyList<Label>(), versionLabels(AboutScreen(versionName = "   ", versionCode = 29L)))
        val unknown = AboutScreen(versionName = null, versionCode = null)
        unknown.server = AboutServer(null, null, null)
        assertFalse("no label may show the word null", wordsOf(unknown.render()).any { it.contains("null") })
    }

    @Test
    fun `the version text is built from the facts and is absent when a fact is missing`() {
        assertEquals("App version: 0.1.0-debug-29a (29)", AboutTexts.versionLine("0.1.0-debug-29a", 29L))
        assertNull(AboutTexts.versionLine(null, 29L))
        assertNull(AboutTexts.versionLine("0.1.0", null))
        assertNull(AboutTexts.versionLine(" ", 29L))
    }

    @Test
    fun `the default render has no version line and no extra node`() {
        val default = AboutScreen().render()
        assertEquals(PAGE_WITHOUT_FACTS, default.nodes.map { it.id })
        assertEquals(listOf("about.setup.title"), nodeOf<Box>(default, "about.part.setup").children.map { it.id })
    }
}
