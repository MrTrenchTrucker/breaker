package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.shared.infopages.AboutLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* The open source licenses of the About screen: the button, the list, one open file at a time, and the taps. */
class AboutLicencesTest {

    private val files = AboutLayout.LICENSES.map { it.file }

    private fun read(name: String): String? = "The text of $name."

    private fun tap(from: AboutLicences, action: String): AboutLicences = checkNotNull(toggled(from, action, ::read))

    private fun screenWith(licences: AboutLicences): AboutScreen = AboutScreen().also { it.licences = licences }

    private fun actionsOf(licences: AboutLicences, state: AboutState = AboutState()): List<Action> =
        everyNode(screenWith(licences).render(state)).filterIsInstance<Action>()

    private fun rowsOf(licences: AboutLicences): List<Box> =
        screenWith(licences).render().nodes.filterIsInstance<Box>().filter { it.id.startsWith("about.licence.") }

    @Test
    fun `the button is on the page before the app has handed in any fact`() {
        val buttons = everyNode(AboutScreen().render()).filterIsInstance<Action>()
        assertEquals(1, buttons.count { it.intent == ScreenIntent.About("LICENCES") })
    }

    @Test
    fun `the closed list is one outlined button`() {
        val button = actionsOf(AboutLicences()).single { it.id == "about.button.licenses" }
        assertEquals("nothing of the list shows while it is closed", emptyList<Box>(), rowsOf(AboutLicences()))
        assertEquals("Open source licenses", button.text)
        assertEquals(KitLook.OUTLINED, button.kit)
        assertEquals(ScreenIntent.About("LICENCES"), button.intent)
    }

    @Test
    fun `the button opens and closes the list`() {
        val open = tap(AboutLicences(), "LICENCES")
        assertTrue(open.open)
        assertEquals(AboutLicences(), tap(tap(open, "LICENCE:NOTICE"), "LICENCES"))
    }

    @Test
    fun `the eleven files give eleven rows that show their readable titles`() {
        val rows = rowsOf(AboutLicences(open = true))
        assertEquals((0 until 11).map { "about.licence.$it" }, rows.map { it.id })
        assertEquals(AboutLayout.LICENSES.map { it.title }, rows.map { (it.children.single() as Label).text })
        assertEquals(files.map { ScreenIntent.About("LICENCE:$it") }, rows.map { it.onClick })
        assertEquals("no row is a kit button, which would draw capitals", 4, actionsOf(AboutLicences(open = true)).size)
    }

    @Test
    fun `a row shows its text under itself, one file at a time, and a second tap hides it`() {
        val first = tap(AboutLicences(open = true), "LICENCE:LICENSE")
        val ids = screenWith(first).render(AboutState()).nodes.map { it.id }
        assertEquals(ids.indexOf("about.licence.0") + 1, ids.indexOf("about.licence.text"))
        val other = tap(first, "LICENCE:licenses/slf4j-api.LICENSE.txt")
        val texts = screenWith(other).render(AboutState()).nodes.filterIsInstance<Label>()
            .filter { it.id == "about.licence.text" }.map { it.text }
        assertEquals(listOf("The text of licenses/slf4j-api.LICENSE.txt."), texts)
        val hidden = tap(other, "LICENCE:licenses/slf4j-api.LICENSE.txt")
        assertNull(hidden.shown)
        assertNull(hidden.text)
    }

    @Test
    fun `a file that cannot be read says so`() {
        val shown = toggled(AboutLicences(open = true), "LICENCE:NOTICE") { null }
        assertEquals("This license could not be read.", shown?.text)
    }

    @Test
    fun `the license texts are read from the folder the app ships them in`() {
        assertEquals("notices", NOTICES_FOLDER)
    }

    @Test
    fun `a tap that is not a licence tap is left to the rows and reaches none of them`() {
        for (action in listOf("LICENCE:not-listed", "LICENCE:", "LICENCE:0", "LICENCE:SLF4J API", "OPEN:LICENSE", "OTHER")) {
            assertNull(toggled(AboutLicences(open = true), action, ::read))
            val every = AboutState(admin = true, updateAvailable = true, installReady = true)
            assertFalse("$action must reach no row", AboutIntentHandler.accepts(action, every))
        }
        for (action in listOf("CHECK", "INSTALL")) assertNull(toggled(AboutLicences(), action, ::read))
    }

    @Test
    fun `no state has two raised buttons with the list closed or open`() {
        for (bits in 0 until 256) {
            val state = AboutState(
                bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0,
                bits and 16 != 0, bits and 32 != 0, bits and 64 != 0, bits and 128 != 0,
            )
            for (licences in listOf(AboutLicences(), AboutLicences(open = true, shown = "NOTICE", text = "t"))) {
                val raised = actionsOf(licences, state).count { it.kit == KitLook.RAISED }
                assertTrue("raised buttons in $state", raised <= 1)
            }
        }
    }

    @Test
    fun `the new words are plain ASCII`() {
        val words = listOf(
            AboutLayout.CONNECTED, AboutLayout.NOT_CONNECTED, AboutLayout.CHECKING_CONNECTION, AboutLayout.SETUP_TITLE,
            AboutLayout.APP_VERSION_LABEL, AboutLayout.SERVER_ADDRESS_LABEL, AboutLayout.SERVER_VERSION_LABEL,
            AboutLayout.LICENSE_UNREADABLE,
        ) + AboutLayout.BUTTONS.map { it.label } + AboutLayout.LICENSES.map { it.title }
        for (word in words) assertTrue("not plain ASCII: $word", word.all { it.code in 32..126 })
    }
}
