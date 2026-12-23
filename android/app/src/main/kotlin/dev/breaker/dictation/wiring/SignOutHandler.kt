package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.OneShotBackground

/** The redraw of Home after a sign-out. A type of its own, so it cannot trade places with the clear. */
internal fun interface SignOutRedraw {
    fun redraw()
}

/**
 * The answer to the sign-out confirm of the Home drawer.
 *
 * The logout runs on [background], never on the main thread. The local sign-out has already happened by the
 * time the logout call returns or throws, so the main post that follows runs either way: it sets the live flag
 * to false first and then redraws Home. A sign-in that ends while the logout call runs has stored a session of its
 * own, so the flag stays live then: the sign-in turn is read right before the logout and compared on the main thread.
 */
internal class SignOutHandler(
    private val authService: AuthService,
    private val sessionLive: SessionLiveState,
    private val background: Background,
    private val main: MainPost,
    private val refresh: SignOutRedraw,
    private val clearAll: () -> Unit,
    private val pushForSignout: () -> Unit,
    private val beforeLogout: () -> Unit = {},
) {
    /** The action the launcher passes to Home as its sign-out answer. Each use signs out once. */
    fun action(): () -> Unit = {
        background.submit {
            // Best-effort push before logout: once the addressed session is gone the queue cannot
            // drain, so push what waits first. Bounded ~5 s and never blocking sign-out.
            try {
                pushForSignout()
            } catch (e: Exception) {
                // A failed or timed-out push never blocks sign-out.
            }
            try {
                // The logout removes the stored session, so whose queue this is gets recorded before it.
                beforeLogout()
            } catch (e: Exception) {
                // With no owner on file the clear below empties the queue; sign-out goes on.
            }
            val turn = sessionLive.liveTurn()
            try {
                authService.logout()
            } catch (e: Exception) {
                // The local sign-out already happened; a failed logout call never reaches the user.
            }
            try {
                // The app's sign-out clear: one call site for every store it empties.
                clearAll()
            } catch (e: Exception) {
                // A failed bulk-clear never reaches the user; it is retried on the next sign-out.
            }
            main.post {
                if (sessionLive.liveTurn() == turn) sessionLive.setLive(false)
                refresh.redraw()
            }
        }
    }
}

/**
 * The sign-out answer for the Home drawer: a [SignOutHandler] over its own background thread and the main
 * looper, returned as the action Home calls once the user confirms. [beforeLogout] records whose queue stays on
 * the phone. [background] and [main] are parameters so that a JVM test can drive this function.
 */
internal fun signOutAction(
    authService: AuthService,
    sessionLive: SessionLiveState,
    clearAll: () -> Unit,
    refresh: SignOutRedraw,
    pushForSignout: () -> Unit,
    beforeLogout: () -> Unit,
    background: Background = OneShotBackground("breaker-signout"),
    main: MainPost = MainLooperPost(),
): () -> Unit = SignOutHandler(
    authService = authService,
    sessionLive = sessionLive,
    background = background,
    main = main,
    refresh = refresh,
    clearAll = clearAll,
    pushForSignout = pushForSignout,
    beforeLogout = beforeLogout,
).action()
