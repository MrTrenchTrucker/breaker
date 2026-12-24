package dev.breaker.dictation.ui.screen.about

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
 * The app passes the installed version name and code in. The screen draws one muted body line,
 * "Version <name> (<code>)", after the notices and before the admin rows. It draws nothing when
 * either fact is missing or when the name is blank, so the text never reads a blank or null.
 */
class AboutVersionLineTest {

    private fun versionLabels(screen: AboutScreen): List<Label> =
        screen.render().nodes.filterIsInstance<Label>().filter { it.id == AboutNodeIds.VERSION }

    @Test
    fun `the version line reads the name and the code in brackets`() {
        val label = versionLabels(AboutScreen(versionName = "0.1.0-debug-29a", versionCode = 29L)).single()
        assertEquals("Version 0.1.0-debug-29a (29)", label.text)
        assertEquals(TypeRole.BODY, label.role)
        assertEquals(PaletteSlot.TEXT_MUTED, label.color)
    }

    @Test
    fun `the version line comes after the notices and before the admin rows`() {
        val state = AboutState(admin = true, updateAvailable = true, installReady = true)
        val ids = AboutScreen(listOf("Notice one: test text only."), "0.1.0-debug-29a", 29L).render(state).nodes.map { it.id }
        assertTrue("the version line must come after the notice", ids.indexOf(AboutNodeIds.VERSION) > ids.indexOf(AboutNodeIds.notice(0)))
        assertTrue("the version line must come before the check row", ids.indexOf(AboutNodeIds.VERSION) < ids.indexOf(AboutNodeIds.CHECK))
        assertTrue("the version line must come before the install row", ids.indexOf(AboutNodeIds.VERSION) < ids.indexOf(AboutNodeIds.INSTALL))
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
        val labels = AboutScreen(versionName = null, versionCode = null).render().nodes.filterIsInstance<Label>()
        assertFalse("no label may show the word null", labels.any { it.text.contains("null") })
    }

    @Test
    fun `the version text is built from the facts and is absent when a fact is missing`() {
        assertEquals("Version 0.1.0-debug-29a (29)", AboutTexts.versionLine("0.1.0-debug-29a", 29L))
        assertNull(AboutTexts.versionLine(null, 29L))
        assertNull(AboutTexts.versionLine("0.1.0", null))
        assertNull(AboutTexts.versionLine(" ", 29L))
    }

    @Test
    fun `the default render has no version line and no extra node`() {
        assertEquals(
            listOf("about.titlebar", "about.rule", AboutNodeIds.BACKGROUND, AboutNodeIds.GAP_HEAD, AboutNodeIds.LINE_1, AboutNodeIds.LINE_2,
                "about.gap.more", "about.section.engines", "about.section.share", "about.section.share.1", "about.section.convoy"),
            AboutScreen().render().nodes.map { it.id },
        )
    }
}
