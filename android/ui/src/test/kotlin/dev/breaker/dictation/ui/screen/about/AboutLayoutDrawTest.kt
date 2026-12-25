package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TagPill
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import dev.breaker.shared.infopages.InfoPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About page of the app against the shared layout: which parts stand in which order, what the setup card holds
 * for which facts, and how the buttons look. The ids, the slots and the spaces are written out here.
 */
class AboutLayoutDrawTest {

    private val everyRow = AboutState(admin = true, updateAvailable = true, installReady = true)
    private val address = "https://breaker.example.org:8443"

    private fun screenWith(server: AboutServer?): AboutScreen =
        AboutScreen(versionName = "1.0.0", versionCode = 100L).also { it.server = server }

    private fun cardOf(screen: AboutScreen, state: AboutState = AboutState()): Box = nodeOf(screen.render(state), "about.part.setup")

    private fun cardIds(screen: AboutScreen, state: AboutState = AboutState()): List<String> = cardOf(screen, state).children.map { it.id }

    @Test
    fun `the parts stand in the order of the layout, each after its gap`() {
        assertEquals(PAGE_WITHOUT_FACTS, AboutScreen().render().nodes.map { it.id })
    }

    @Test
    fun `the gaps are large between parts and small under a heading and between buttons`() {
        val sizes = AboutScreen().render().nodes.filterIsInstance<Spacer>().associate { it.id to it.size }
        val expected = PAGE_WITHOUT_FACTS.filter { it.startsWith("about.gap.") }.associateWith { id ->
            if (id.endsWith(".heading") || id.startsWith("about.gap.button.")) Space.S else Space.L
        }
        assertEquals(expected, sizes)
    }

    @Test
    fun `headings and the convoy line are in the text colour and the paragraphs are muted`() {
        val screen = AboutScreen().render()
        val expected = mapOf(
            "about.part.privacy.heading" to PaletteSlot.TEXT,
            "about.part.privacy" to PaletteSlot.TEXT_MUTED,
            "about.setup.title" to PaletteSlot.TEXT,
            "about.part.credits.heading" to PaletteSlot.TEXT,
            "about.part.credits" to PaletteSlot.TEXT_MUTED,
            "about.part.convoy" to PaletteSlot.TEXT,
        )
        for ((id, color) in expected) {
            val label = nodeOf<Label>(screen, id)
            assertEquals("the colour of $id", color, label.color)
            assertEquals("the role of $id", TypeRole.BODY, label.role)
            assertFalse("$id must be drawn as it is written", label.caps)
        }
    }

    @Test
    fun `the setup card has the look of a card and holds its title without any fact`() {
        val card = cardOf(AboutScreen())
        val title = Label("about.setup.title", "Your setup", TypeRole.BODY, PaletteSlot.TEXT)
        assertEquals(
            Box("about.part.setup", PaletteSlot.SURFACE, listOf(title), outline = PaletteSlot.TRIM, pad = Space.M, gap = Space.S),
            card,
        )
    }

    @Test
    fun `with every fact the card holds each row of the layout in the layout's order`() {
        val screen = screenWith(AboutServer(address, true, "1.0.0"))
        val rows = listOf("about.setup.title", "about.setup.app-version", "about.setup.server-version", "about.setup.server-address", "about.check")
        assertEquals(rows, cardIds(screen, AboutState(admin = true)))
        assertEquals(rows + listOf("about.install", "about.status"), cardIds(screen, everyRow))
        val idOf = mapOf("check-for-updates" to "about.check", "install-update" to "about.install")
        assertEquals(
            "the rows of the layout for the app",
            AboutLayout.setupRows(InfoPlatform.APP).map { idOf[it.id] ?: "about.setup.${it.id}" },
            cardIds(screen, everyRow) - listOf("about.setup.title", "about.status"),
        )
    }

    @Test
    fun `the versions are muted lines of the form label, colon, value`() {
        val screen = screenWith(AboutServer(address, true, "1.0.1")).render()
        assertEquals(
            Label("about.setup.app-version", "App version: 1.0.0 (100)", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
            nodeOf<Label>(screen, "about.setup.app-version"),
        )
        assertEquals(
            Label("about.setup.server-version", "Server version: 1.0.1", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
            nodeOf<Label>(screen, "about.setup.server-version"),
        )
    }

    @Test
    fun `the state stands beside the address once it is known, and under it while it is asked`() {
        val states = listOf(
            Triple(true, "Connected", PaletteSlot.STATE_SENT),
            Triple(false, "Not connected", PaletteSlot.STATE_DANGER),
            Triple(null, "Checking the connection...", PaletteSlot.TEXT_MUTED),
        )
        for ((connected, word, color) in states) {
            val expected = Box(
                id = "about.setup.server-address",
                background = PaletteSlot.SURFACE,
                horizontal = connected != null,
                gap = Space.S,
                children = listOf(
                    Label("about.setup.server-address.text", "Server address: $address", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
                    TagPill("about.setup.server-address.status", word, color),
                ),
            )
            for (version in listOf(null, "1.0.0")) {
                val drawn = nodeOf<Box>(screenWith(AboutServer(address, connected, version)).render(), "about.setup.server-address")
                assertEquals("the address row for connected = $connected, version $version", expected, drawn)
            }
        }
    }

    @Test
    fun `a missing or blank fact leaves out its own row and no other`() {
        val all = listOf("about.setup.title", "about.setup.app-version", "about.setup.server-version", "about.setup.server-address")
        assertEquals(all, cardIds(screenWith(AboutServer(address, true, "1.0.0"))))
        for (missing in listOf(null, "", "  ")) {
            assertEquals("no address: '$missing'", all - "about.setup.server-address", cardIds(screenWith(AboutServer(missing, true, "1.0.0"))))
            assertEquals("no server version: '$missing'", all - "about.setup.server-version", cardIds(screenWith(AboutServer(address, true, missing))))
            val unnamed = AboutScreen(versionName = missing, versionCode = 100L).also { it.server = AboutServer(address, true, "1.0.0") }
            assertEquals("no app version: '$missing'", all - "about.setup.app-version", cardIds(unnamed))
        }
        val uncoded = AboutScreen(versionName = "1.0.0", versionCode = null).also { it.server = AboutServer(address, true, "1.0.0") }
        assertEquals("no version code", all - "about.setup.app-version", cardIds(uncoded))
    }

    @Test
    fun `the four buttons are outlined and carry the words and the actions of the layout`() {
        val buttons = everyNode(AboutScreen().render()).filterIsInstance<Action>()
        val repo = "OPEN:https://github.com/MrTrenchTrucker/breaker"
        val expected = listOf(
            Triple("about.button.source-code", "Source code on GitHub", repo),
            Triple("about.button.report-problem", "Report a problem", "$repo/issues"),
            Triple("about.button.share-and-star", "Share and star on GitHub", repo),
            Triple("about.button.licenses", "Open source licenses", "LICENCES"),
        ).map { (id, text, action) ->
            Action(id, text, emphasis = Emphasis.SECONDARY, intent = ScreenIntent.About(action), kit = KitLook.OUTLINED)
        }
        assertEquals(expected, buttons)
    }

    @Test
    fun `no license word and no given notice is on the page while the licenses are closed`() {
        val notice = "This app includes a model, licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/)."
        val screen = AboutScreen(listOf(notice), "1.0.0", 100L)
        screen.server = AboutServer(address, true, "1.0.0")
        // The text of a node names every field it has, so a word in a kind of node added later is found too.
        val drawn = screen.render(everyRow).nodes.joinToString("\n")
        for (word in listOf("Apache", "CC BY", "NOTICE", "creativecommons", notice)) {
            assertFalse("the closed page must not show: $word", drawn.contains(word))
        }
        assertTrue("the page that was read must be the whole page", drawn.contains("about.part.convoy") && drawn.contains(address))
    }
}
