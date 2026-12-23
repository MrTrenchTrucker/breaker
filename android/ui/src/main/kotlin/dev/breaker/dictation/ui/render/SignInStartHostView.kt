package dev.breaker.dictation.ui.render

import android.content.Context
import android.widget.FrameLayout
import dev.breaker.dictation.ui.SignInStartControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.signin.SignInStartIntentHandler
import dev.breaker.dictation.ui.screen.signin.SignInStartNodeIds
import dev.breaker.dictation.ui.screen.signin.SignInStartState
import dev.breaker.dictation.ui.screen.signin.SignInStartTexts
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/*
 * The view the app puts on the display for the sign-in start screen.
 *
 * It renders the kit nodes only: the server line, the sign-in control, its hint, the blank-address hint when no
 * server address is set, the state line when there is one, and a Cancel while the website is awaited. It is a
 * frame layout and not a scroll view, because the settings column scrolls it. The server address and the session
 * flag are read again at each drawing and are never kept here; the finished line holds only while the session is
 * live. Nothing it draws holds a code, a key or a link. Everything here runs on the main thread, as the auth
 * host does.
 */
internal class SignInStartHostView(
    context: Context,
    private val theme: Theme,
    private val serverUrl: () -> String,
    private val sessionLive: () -> Boolean,
    private val handler: SignInStartIntentHandler,
) : FrameLayout(context), SignInStartControl {

    init {
        show()
    }

    /** Draws the view again each time it is attached to the window, so a change made while it is off screen shows. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        show()
    }

    /** Replaces the child with the screen for the state held, reading the session and the server address at this drawing. */
    private fun show() {
        handler.settle(sessionLive())
        removeAllViews()
        val nodes = listOf(buildSignInStart(handler.current(), serverUrl()))
        addView(renderer.render(Screen("signin", SignInStartTexts.ACTION, nodes), theme, ::onIntent))
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
    }

    /** A tap on a control goes to the handler, and the screen is drawn again from the state it holds. */
    private fun onIntent(intent: ScreenIntent) {
        if (intent is ScreenIntent.Setup) {
            when (intent.action) {
                SignInStartNodeIds.START -> handler.tap()
                SignInStartNodeIds.CANCEL -> handler.cancel()
            }
        }
        show()
    }

    override fun idle() {
        handler.change(SignInStartState.Idle)
        show()
    }

    override fun opening() {
        handler.change(SignInStartState.Opening)
        show()
    }

    override fun waiting() {
        handler.change(SignInStartState.Waiting)
        show()
    }

    override fun refused(noServer: Boolean) {
        handler.change(handler.refusalState(noServer))
        show()
    }

    override fun returned(finished: Boolean) {
        handler.change(handler.returnState(finished))
        show()
    }

    override fun refresh() {
        show()
    }

    private val renderer get() = ScreenRenderer(context)
}

/**
 * Builds the tree for [state]: the server line, the control, its hint, the blank-address hint when [address]
 * is blank, the state line when there is one, and the Cancel while the website is awaited. [address] is the
 * server address as stored.
 */
internal fun buildSignInStart(state: SignInStartState, address: String): Box = Box(
    id = "signin",
    background = PaletteSlot.BACKGROUND,
    children = buildList {
        add(Label(SignInStartNodeIds.SERVER, SignInStartTexts.serverLine(address), TypeRole.BODY, PaletteSlot.TEXT_MUTED))
        add(Action(SignInStartNodeIds.START, SignInStartTexts.ACTION, intent = ScreenIntent.Setup(SignInStartNodeIds.START), kit = KitLook.RAISED))
        add(Label(SignInStartNodeIds.HINT, SignInStartTexts.HINT, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
        SignInStartTexts.serverHint(address)?.let { add(Label(SignInStartNodeIds.HINT_SERVER, it, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
        SignInStartTexts.stateLine(state)?.let { add(Label(SignInStartNodeIds.STATE, it, TypeRole.BODY, PaletteSlot.TEXT)) }
        if (state == SignInStartState.Waiting) {
            add(Action(SignInStartNodeIds.CANCEL, SignInStartTexts.CANCEL, intent = ScreenIntent.Setup(SignInStartNodeIds.CANCEL), kit = KitLook.OUTLINED))
        }
    },
)
