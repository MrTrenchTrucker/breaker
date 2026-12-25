package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.TagPill
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/*
 * How the About tests read a drawn page. The setup card holds nodes of its own, so every search goes through the
 * whole tree: a search over the top level only would miss them and pass without looking.
 */

/** The ids of the page before the app has handed in any fact, from the title bar down. */
internal val PAGE_WITHOUT_FACTS: List<String> = listOf(
    "about.titlebar", "about.rule", "about.background", "about.gap.head",
    "about.part.intro",
    "about.gap.privacy", "about.part.privacy.heading", "about.gap.privacy.heading", "about.part.privacy",
    "about.gap.setup", "about.part.setup",
    "about.gap.credits", "about.part.credits.heading", "about.gap.credits.heading", "about.part.credits",
    "about.gap.buttons", "about.button.source-code",
    "about.gap.button.report-problem", "about.button.report-problem",
    "about.gap.button.share-and-star", "about.button.share-and-star",
    "about.gap.button.licenses", "about.button.licenses",
    "about.gap.convoy", "about.part.convoy",
)

/** Every node of [screen], the children of its boxes included. */
internal fun everyNode(screen: Screen): List<Node> = screen.nodes.flatMap { it.flatten() }

/** The one node of [screen] with the id [id], as a [T]; fails by name when it is missing, double or of another kind. */
internal inline fun <reified T : Node> nodeOf(screen: Screen, id: String): T {
    val found = everyNode(screen).filter { it.id == id }
    assertEquals("nodes with the id $id", 1, found.size)
    val node = found.single()
    assertTrue("$id must be a ${T::class.java.simpleName} and is $node", node is T)
    return node as T
}

/** The check and install buttons of [screen], in order. */
internal fun updaterRows(screen: Screen): List<Action> =
    everyNode(screen).filterIsInstance<Action>().filter { it.id == "about.check" || it.id == "about.install" }

/** The words [screen] shows outside its buttons, in order. */
internal fun wordsOf(screen: Screen): List<String> = everyNode(screen).mapNotNull { node ->
    when (node) {
        is Label -> node.text
        is LinkedText -> node.text
        is TagPill -> node.text
        else -> null
    }
}
