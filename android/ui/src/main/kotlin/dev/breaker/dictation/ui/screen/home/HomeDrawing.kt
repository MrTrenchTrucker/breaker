package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.screen.CollapsibleText
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten

/**
 * Decides which Home page is on display after a tap and after a redraw.
 *
 * The app owns the facts of a page and gives them again for every drawing. The taps own the open parts
 * of the page: the open drawer, the open transcript card and the open sign-out question.
 * The handler takes a whole state, so facts alone would shut them all. [show] therefore reads them off
 * the page [handler] drew for the last tap and puts them with the facts.
 *
 * The question belongs to a live session: it is forgotten when the facts say the session is not live, and
 * only another tap on Sign out opens it again.
 *
 * The Home view reaches the handler through this class only. It names no platform type, so a JVM test
 * drives the same steps the view does. Call it from one thread at a time; it does no locking.
 *
 * @param handler acts on the taps and draws the page.
 */
internal class HomeDrawing(private val handler: HomeIntentHandler) {

    /** The page the handler drew for the last tap, or null before the first. Only a tap changes the open parts. */
    private var tapped: Screen? = null

    /** Whether the sign-out question stands. A tap sets it; the end of the session clears it. */
    private var asked: Boolean = false

    /** Whether a tap on Sign out came after the last [show]. */
    private var askedSinceShown: Boolean = false

    /**
     * Whether the page of the last [show] is the one a tap on Sign out opened the question on. The view brings
     * the question into sight for that page only, so a person who scrolls away is not taken back by a redraw.
     */
    var questionOpened: Boolean = false
        private set

    /** The state behind the page on display: the facts, and the open parts the taps own. */
    var state: HomeState = HomeState()
        private set

    /** Acts on [intent]. The page on display follows with the next [show]. */
    fun handle(intent: ScreenIntent): Screen {
        val screen = handler.handle(intent)
        tapped = screen
        asked = screen.nodes.flatMap { it.flatten() }.any { it.id == HomeNodeIds.CONFIRM_BLOCK }
        if (intent is ScreenIntent.Home && intent.action == HomeActions.SIGN_OUT_ASK) askedSinceShown = true
        return screen
    }

    /**
     * The page to display for [facts]; the drawer and the card stay as the taps left them, and so does the
     * question while the session is live.
     */
    fun show(facts: HomeState): Screen {
        val nodes: List<Node> = tapped?.nodes.orEmpty().flatMap { it.flatten() }
        asked = asked && facts.sessionLive
        questionOpened = asked && askedSinceShown
        askedSinceShown = false
        val next = facts.copy(
            menuOpen = nodes.any { it.id == HomeNodeIds.DRAWER_PANEL },
            opened = nodes.any { it is CollapsibleText && it.opened },
            confirmSignOut = asked,
        )
        state = next
        return handler.show(next)
    }

    /** The notice the page shows, or null when there is none. */
    fun notice(): String? = handler.notice()
}
