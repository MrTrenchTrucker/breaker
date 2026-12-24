package dev.breaker.shared.infopages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The two real sources and the pictures, read from the class path as the app reads them. */
class InfoPagesSourcesTest {

    private fun ids(page: InfoPage, platform: InfoPlatform): List<String> = InfoPages.sections(page, platform).map { it.id }

    private fun refusalOf(block: () -> Unit): Pair<InfoPagesError, String?> {
        try {
            block()
        } catch (refusal: InfoPagesException) {
            return refusal.reason to refusal.sectionId
        }
        fail("nothing was refused")
        error("not reached")
    }

    @Test
    fun `the tour has its sections for each platform in the same order`() {
        val app = ids(InfoPage.HOW_IT_WORKS, InfoPlatform.APP)
        val web = ids(InfoPage.HOW_IT_WORKS, InfoPlatform.WEB)
        assertEquals(
            listOf(
                "permissions", "microphone", "overlay", "notifications", "accessibility", "keyboard-tile",
                "start-page", "talk", "history", "appearance", "where", "wake", "model", "training", "tile", "move-tile",
            ),
            app,
        )
        assertEquals("the website shows every section of the app, in the same order", app, web.filter { it in app })
    }

    @Test
    fun `About has the same five parts on both platforms and none has a heading`() {
        for (platform in InfoPlatform.entries) {
            assertEquals(listOf("what", "privacy", "engines", "share", "convoy"), ids(InfoPage.ABOUT, platform))
            for (section in InfoPages.sections(InfoPage.ABOUT, platform)) assertNull(section.id, section.title)
        }
    }

    @Test
    fun `every picture the tour names is packaged as a PNG`() {
        val named = InfoPages.sections(InfoPage.HOW_IT_WORKS, InfoPlatform.APP).mapNotNull { it.picture }
        assertEquals(10, named.size)
        val head = listOf(0x89, 0x50, 0x4E, 0x47)
        for (name in named) assertEquals(name, head, InfoPages.picture(name).take(4).map { it.toInt() and 0xFF })
    }

    @Test
    fun `a picture that is not packaged is refused by name of the reason`() {
        assertEquals(InfoPagesError.MISSING_PICTURE to null, refusalOf { InfoPages.picture("no-such-picture") })
    }

    @Test
    fun `a source that is not packaged is refused`() {
        assertEquals(InfoPagesError.MISSING_SOURCE to null, refusalOf { InfoPages.sourceOf("no-such-page.txt") })
    }

    @Test
    fun `the closing line of About is a convoy of trucks`() {
        val truck = String(Character.toChars(0x1F69B))
        val last = InfoPages.sections(InfoPage.ABOUT, InfoPlatform.APP).last()
        assertEquals(listOf(List(6) { truck }.joinToString(" ")), last.paragraphs)
        assertTrue(last.id == "convoy")
    }
}
