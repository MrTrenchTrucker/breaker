package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About screen's rows, checked on its rendered tree.
 *
 * The default face is the title bar and the two body lines, with no row and no
 * sentence. An admin state adds the rows the decision allows and the one status
 * sentence it names.
 */
class AboutScreenRowsTest {

    private val screen = AboutScreen()

    @Test
    fun `the default render is today's tree and nothing else`() {
        val rendered = screen.render()
        assertEquals(
            "the default face must be the title bar, the gap under it, what Breaker is, the privacy line and the closing parts",
            listOf("about.titlebar", "about.rule", AboutNodeIds.BACKGROUND, AboutNodeIds.GAP_HEAD, AboutNodeIds.LINE_1, AboutNodeIds.LINE_2,
                "about.gap.more", "about.section.engines", "about.section.share", "about.section.share.1", "about.section.convoy"),
            rendered.nodes.map { it.id },
        )
        val body = rendered.nodes.filterIsInstance<Label>().filter { it.role == TypeRole.BODY }
        assertEquals(
            "the default face must carry the parts of the shared source",
            InfoPages.sections(InfoPage.ABOUT, InfoPlatform.APP).flatMap { it.paragraphs },
            body.map { it.text },
        )
        assertEquals("the default face must have no actions", 0, rendered.nodes.filterIsInstance<Action>().size)
    }

    @Test
    fun `an admin sees the check row and no other row when nothing is offered`() {
        val rendered = screen.render(AboutState(admin = true))
        val actions = rendered.nodes.filterIsInstance<Action>()
        assertEquals(listOf(AboutNodeIds.CHECK), actions.map { it.id })
        assertEquals(AboutTexts.CHECK_LABEL, actions.single().text)
        assertEquals(ScreenIntent.About(AboutActions.CHECK), actions.single().intent)
    }

    @Test
    fun `an available and ready update adds the install row after the check row`() {
        val rendered = screen.render(AboutState(admin = true, updateAvailable = true, installReady = true))
        val actions = rendered.nodes.filterIsInstance<Action>()
        assertEquals(listOf(AboutNodeIds.CHECK, AboutNodeIds.INSTALL), actions.map { it.id })
        assertEquals(AboutTexts.INSTALL, actions[1].text)
        assertEquals(ScreenIntent.About(AboutActions.INSTALL), actions[1].intent)
    }

    @Test
    fun `an available update that is not ready shows the sentence and no install row`() {
        val state = AboutState(admin = true, updateAvailable = true)
        val actions = screen.render(state).nodes.filterIsInstance<Action>()
        assertEquals("only the check row may show", listOf(AboutNodeIds.CHECK), actions.map { it.id })
        assertEquals("the sentence must say an update is available", AboutTexts.OFFERED, statusOf(state))
    }

    @Test
    fun `a ready build with no available update shows no install row and no sentence`() {
        val state = AboutState(admin = true, installReady = true)
        val actions = screen.render(state).nodes.filterIsInstance<Action>()
        assertEquals("only the check row may show", listOf(AboutNodeIds.CHECK), actions.map { it.id })
        assertEquals("ready alone must draw no sentence", null, statusOf(state))
    }

    @Test
    fun `a non-admin sees the install row and the offered sentence when an update is available`() {
        val rendered = screen.render(AboutState(admin = false, updateAvailable = true, installReady = true))
        val actions = rendered.nodes.filterIsInstance<Action>()
        assertEquals("a non-admin must see the install row", listOf(AboutNodeIds.INSTALL), actions.map { it.id })
        assertEquals("the sentence must say an update is available", AboutTexts.OFFERED, statusOf(AboutState(admin = false, updateAvailable = true, installReady = true)))
    }

    @Test
    fun `a non-admin sees no row and no sentence when no update is available`() {
        val rendered = screen.render(AboutState(admin = false, updateAvailable = false, installReady = false, checking = false, installing = false, failed = false, upToDate = false))
        assertEquals("a non-admin must see no row", 0, rendered.nodes.filterIsInstance<Action>().size)
        assertEquals("a non-admin must see no sentence", 0, statusLabels(rendered).size)
    }

    @Test
    fun `a person who is not an admin gets the install decision when update available`() {
        val state = AboutState(admin = false, updateAvailable = true, installReady = true)
        assertEquals("the decision for a non-admin must contain install", AboutDecision(setOf(AboutActions.INSTALL), AboutTexts.OFFERED), decideAbout(state))
    }

    @Test
    fun `a person who is not an admin gets no decision when no update available`() {
        val state = AboutState(admin = false, updateAvailable = false, installReady = false)
        assertEquals("the decision for a non-admin must be empty", AboutDecision(emptySet(), null), decideAbout(state))
    }

    @Test
    fun `the decision never contains a rollback row in any state combination`() {
        val allowed = setOf(AboutActions.CHECK, AboutActions.INSTALL)
        var count = 0
        for (bits in 0 until 128) {
            val state = AboutState(
                admin = (bits and 1) != 0,
                updateAvailable = (bits and 2) != 0,
                installReady = (bits and 4) != 0,
                checking = (bits and 8) != 0,
                installing = (bits and 16) != 0,
                failed = (bits and 32) != 0,
                upToDate = (bits and 64) != 0,
            )
            val rows = decideAbout(state).rows
            assertTrue("state $bits offers a row other than the check and install rows: $rows", allowed.containsAll(rows))
            count += 1
        }
        assertEquals("the loop must cover all 128 combinations", 128, count)
    }

    @Test
    fun `each sentence appears for its state`() {
        assertEquals(AboutTexts.CHECKING, statusOf(AboutState(admin = true, checking = true)))
        assertEquals(AboutTexts.INSTALLING, statusOf(AboutState(admin = true, installing = true)))
        assertEquals(AboutTexts.FAILED, statusOf(AboutState(admin = true, failed = true)))
        assertEquals(AboutTexts.OFFERED, statusOf(AboutState(admin = true, updateAvailable = true)))
        assertEquals(AboutTexts.UP_TO_DATE, statusOf(AboutState(admin = true, upToDate = true)))
        assertEquals("an admin with no phase has no sentence", null, statusOf(AboutState(admin = true)))
    }

    @Test
    fun `the sentence priority holds`() {
        assertEquals(
            "installing beats everything",
            AboutTexts.INSTALLING,
            statusOf(AboutState(admin = true, installing = true, checking = true, failed = true, updateAvailable = true, upToDate = true)),
        )
        assertEquals(
            "checking beats failed, an available update and up to date",
            AboutTexts.CHECKING,
            statusOf(AboutState(admin = true, checking = true, failed = true, updateAvailable = true, upToDate = true)),
        )
        assertEquals(
            "failed beats an available update and up to date",
            AboutTexts.FAILED,
            statusOf(AboutState(admin = true, failed = true, updateAvailable = true, upToDate = true)),
        )
        assertEquals(
            "an available update beats up to date",
            AboutTexts.OFFERED,
            statusOf(AboutState(admin = true, updateAvailable = true, upToDate = true)),
        )
        assertEquals(
            "an available and ready update beats up to date",
            AboutTexts.OFFERED,
            statusOf(AboutState(admin = true, updateAvailable = true, installReady = true, upToDate = true)),
        )
        assertEquals(AboutTexts.UP_TO_DATE, statusOf(AboutState(admin = true, upToDate = true)))

        // Non-admin priority: installing, refused, failed, offered (no checking, no upToDate)
        assertEquals(
            "installing beats everything for non-admin",
            AboutTexts.INSTALLING,
            statusOf(AboutState(admin = false, installing = true, failed = true, updateAvailable = true)),
        )
        assertEquals(
            "refused beats failed and offered for non-admin",
            AboutTexts.REFUSED,
            statusOf(AboutState(admin = false, installRefused = true, failed = true, updateAvailable = true)),
        )
        assertEquals(
            "failed beats offered for non-admin",
            AboutTexts.FAILED,
            statusOf(AboutState(admin = false, failed = true, updateAvailable = true)),
        )
        assertEquals(
            "offered for non-admin",
            AboutTexts.OFFERED,
            statusOf(AboutState(admin = false, updateAvailable = true)),
        )
    }

    @Test
    fun `the status sentence is one label with the status id`() {
        val rendered = screen.render(AboutState(admin = true, checking = true))
        val status = statusLabels(rendered)
        assertEquals(1, status.size)
        assertEquals(AboutNodeIds.STATUS, status.single().id)
        assertEquals(TypeRole.BODY, status.single().role)
        assertTrue("the status label must carry the sentence", status.single().text.isNotEmpty())
    }

    private fun statusLabels(rendered: dev.breaker.dictation.ui.screen.Screen): List<Label> =
        rendered.nodes.filterIsInstance<Label>().filter { it.id == AboutNodeIds.STATUS }

    private fun statusOf(state: AboutState): String? = statusLabels(screen.render(state)).singleOrNull()?.text
}
