package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The app hands the About screen the notice of a speech model. The page does not show it: a license text stands only
 * behind the "Open source licenses" button, where the same notice is the second row.
 */
class AboutNoticesTest {

    private val ownerText = "This app includes the Parakeet TDT 0.6B v3 model by NVIDIA Corporation (https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3), licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/). Model weights were converted/quantized from the original."

    private val screen = AboutScreen(listOf(ownerText))
    private val everyRow = AboutState(admin = true, updateAvailable = true, installReady = true)

    /** The text of a node names every field it has, so the notice is found in any kind of node. */
    private fun holdsNotice(page: Screen): Boolean = page.nodes.joinToString("\n").contains(ownerText)

    @Test
    fun `the notice text does not reach the page`() {
        assertFalse(holdsNotice(screen.render()))
        assertTrue("the search must find a notice that is drawn", holdsNotice(Screen("s", "t", listOf(noticeLabel()))))
    }

    @Test
    fun `no node has the id of a notice`() {
        assertEquals(emptyList<String>(), everyNode(screen.render()).map { it.id }.filter { it.startsWith("about.notices") })
    }

    @Test
    fun `the notice is not in the admin tree either`() {
        val page = screen.render(everyRow)
        assertEquals("the updater rows of an admin are on the page that was read", 2, updaterRows(page).size)
        assertFalse(holdsNotice(page))
        assertEquals(emptyList<String>(), everyNode(page).map { it.id }.filter { it.startsWith("about.notices") })
    }

    @Test
    fun `the page is the same with and without a notice`() {
        assertEquals(AboutScreen().render(), screen.render())
    }

    @Test
    fun `the page of an admin is the same with and without a notice`() {
        assertEquals(AboutScreen().render(everyRow), screen.render(everyRow))
    }

    private fun noticeLabel() = Label("n", ownerText, TypeRole.BODY, PaletteSlot.TEXT)
}
