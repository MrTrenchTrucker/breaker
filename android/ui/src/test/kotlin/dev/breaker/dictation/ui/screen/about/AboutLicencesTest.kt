package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.ScreenIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* The open source licenses of the About screen: the list, one open file at a time, and the taps. */
class AboutLicencesTest {

    private val names = listOf("NOTICE", "LICENSE") + (1..8).map { "licenses/text$it.txt" }

    private fun read(name: String): String? = "The text of $name."

    private fun tap(from: AboutLicences, action: String): AboutLicences = checkNotNull(toggled(from, action, ::read))

    private fun screenWith(licences: AboutLicences?): AboutScreen = AboutScreen().also { it.licences = licences }

    private fun actionsOf(licences: AboutLicences?, state: AboutState = AboutState()): List<Action> =
        screenWith(licences).render(state).nodes.filterIsInstance<Action>()

    @Test
    fun `without names there is no button`() {
        assertEquals(emptyList<Action>(), actionsOf(null))
        assertEquals(emptyList<Action>(), actionsOf(AboutLicences(emptyList())))
    }

    @Test
    fun `the closed list is one outlined button`() {
        val button = actionsOf(AboutLicences(names)).single()
        assertEquals("about.licences", button.id)
        assertEquals("Open source licenses", button.text)
        assertEquals(KitLook.OUTLINED, button.kit)
        assertEquals(ScreenIntent.About("LICENCES"), button.intent)
    }

    @Test
    fun `the button opens and closes the list`() {
        val open = tap(AboutLicences(names), "LICENCES")
        assertTrue(open.open)
        assertEquals(AboutLicences(names), tap(tap(open, "LICENCE:NOTICE"), "LICENCES"))
    }

    @Test
    fun `the ten files give ten rows that show their file names`() {
        val rows = actionsOf(AboutLicences(names, open = true)).drop(1)
        assertEquals((0 until 10).map { "about.licence.$it" }, rows.map { it.id })
        assertEquals(listOf("NOTICE", "LICENSE") + (1..8).map { "text$it.txt" }, rows.map { it.text })
        assertEquals(names.map { ScreenIntent.About("LICENCE:$it") }, rows.map { it.intent })
        assertEquals(List(10) { KitLook.TEXT }, rows.map { it.kit })
    }

    @Test
    fun `a row shows its text under itself, one file at a time, and a second tap hides it`() {
        val first = tap(AboutLicences(names, open = true), "LICENCE:LICENSE")
        val ids = screenWith(first).render(AboutState()).nodes.map { it.id }
        assertEquals(ids.indexOf("about.licence.1") + 1, ids.indexOf("about.licence.text"))
        val other = tap(first, "LICENCE:licenses/text3.txt")
        val texts = screenWith(other).render(AboutState()).nodes.filterIsInstance<Label>()
            .filter { it.id == "about.licence.text" }.map { it.text }
        assertEquals(listOf("The text of licenses/text3.txt."), texts)
        val hidden = tap(other, "LICENCE:licenses/text3.txt")
        assertNull(hidden.shown)
        assertNull(hidden.text)
    }

    @Test
    fun `a file that cannot be read says so`() {
        val shown = toggled(AboutLicences(names, open = true), "LICENCE:NOTICE") { null }
        assertEquals("This license could not be read.", shown?.text)
    }

    @Test
    fun `a tap that is not a licence tap is left to the rows and reaches none of them`() {
        for (action in listOf("LICENCE:not-listed", "LICENCE:", "OTHER")) {
            assertNull(toggled(AboutLicences(names, open = true), action, ::read))
            val every = AboutState(admin = true, updateAvailable = true, installReady = true)
            assertFalse("$action must reach no row", AboutIntentHandler.accepts(action, every))
        }
        for (action in listOf("CHECK", "INSTALL")) assertNull(toggled(AboutLicences(names), action, ::read))
    }

    @Test
    fun `no state has two raised buttons with the list closed or open`() {
        for (bits in 0 until 256) {
            val state = AboutState(
                bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0,
                bits and 16 != 0, bits and 32 != 0, bits and 64 != 0, bits and 128 != 0,
            )
            for (licences in listOf(AboutLicences(names), AboutLicences(names, open = true, shown = "NOTICE", text = "t"))) {
                val raised = actionsOf(licences, state).count { it.kit == KitLook.RAISED }
                assertTrue("raised buttons in $state", raised <= 1)
            }
        }
    }

    @Test
    fun `the names are NOTICE, LICENSE and then the rest, one folder deep`() {
        val assets = mapOf(
            "notices" to listOf("licenses", "LICENSE", "NOTICE"),
            "notices/licenses" to listOf("b.txt", "a.txt"),
        )
        assertEquals(
            listOf("NOTICE", "LICENSE", "licenses/a.txt", "licenses/b.txt"),
            noticeNames { assets[it].orEmpty() },
        )
    }

    @Test
    fun `the new words are plain ASCII`() {
        val words = listOf(
            AboutTexts.SERVER_CONNECTED, AboutTexts.SERVER_NOT_CONNECTED, AboutTexts.SERVER_CHECKING,
            AboutTexts.serverAddress("h"), AboutTexts.serverVersion("v"), AboutTexts.LICENCES_LABEL,
            AboutTexts.LICENCE_UNREADABLE,
        )
        for (word in words) assertTrue("not plain ASCII: $word", word.all { it.code in 32..126 })
    }
}
