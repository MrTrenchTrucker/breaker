package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.shared.infopages.AboutLayout
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * No number of given notices adds anything to the About screen: no label, no id, no word and no web address. The
 * notice of the speech model is reached through its row in the license panel.
 */
class AboutNoticeLabelsTest {

    private val first = "Notice one: test text only."
    private val second = "Notice two: test text only, see https://example.com/notice."

    private fun noticeWords(screen: Screen): List<String> =
        wordsOf(screen).filter { it.contains("Notice", ignoreCase = true) || it.contains("://") }

    @Test
    fun `two passed notices draw no label`() {
        assertEquals(emptyList<String>(), noticeWords(AboutScreen(listOf(first, second)).render()))
    }

    @Test
    fun `the page with notices and updater rows is the page without notices`() {
        val state = AboutState(admin = true, updateAvailable = true, installReady = true)
        val ids = everyNode(AboutScreen(listOf(first, second)).render(state)).map { it.id }
        assertEquals(everyNode(AboutScreen().render(state)).map { it.id }, ids)
        assertTrue("the check row must be on the page that was read", AboutNodeIds.CHECK in ids)
    }

    @Test
    fun `no id is kept for a notice`() {
        val ids = everyNode(AboutScreen(listOf(first, second)).render()).map { it.id }
        assertEquals(emptyList<String>(), ids.filter { it.contains("notice") })
    }

    @Test
    fun `an empty notice list and no list at all draw the parts of the shared source and nothing else`() {
        val empty = AboutScreen(emptyList()).render()
        val default = AboutScreen().render()
        assertEquals("an empty list must draw the default page", default, empty)
        assertEquals(
            "the default screen must carry the parts of the shared source and nothing else",
            InfoPages.sections(InfoPage.ABOUT, InfoPlatform.APP).flatMap { listOfNotNull(it.title) + it.paragraphs },
            wordsOf(default) - listOf(AboutTexts.TITLE, AboutLayout.SETUP_TITLE),
        )
    }

    @Test
    fun `no web address is written out on the page`() {
        val screen = AboutScreen(listOf(second), "1.0.0", 100L).render(AboutState(admin = true))
        assertEquals(emptyList<String>(), wordsOf(screen).filter { it.contains("://") || it.contains("github.com") })
    }

    @Test
    fun `with the panel open the notice of the speech model is its second row, and the given notices are in no label`() {
        val screen = AboutScreen(listOf(first, second))
        val without = AboutScreen()
        for (page in listOf(screen, without)) page.licences = AboutLicences(open = true)
        val words = wordsOf(screen.render())
        assertEquals(emptyList<String>(), words.filter { first in it || second in it })
        assertEquals("the open panel must be the same with and without notices", without.render(), screen.render())
        val title = nodeOf<Label>(screen.render(), "about.licence.1.title").text
        assertTrue("the second row must name the model and its license: $title", title.contains("Parakeet") && title.contains("CC BY 4.0"))
    }
}
