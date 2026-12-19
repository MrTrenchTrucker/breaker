package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.signin.SignInStartNodeIds
import dev.breaker.dictation.ui.screen.signin.SignInStartState
import org.junit.Assert.assertEquals
import org.junit.Test

/** The website sign-in button is the primary button: it is drawn with the raised kit, as the Download buttons are. */
class SignInStartButtonStyleTest {

    @Test
    fun `the website sign-in button is drawn with the raised kit like the Download buttons`() {
        val start = buildSignInStart(SignInStartState.Idle, "https://example.test")
            .children.filterIsInstance<Action>().single { it.id == SignInStartNodeIds.START }
        assertEquals("the start button kit", KitLook.RAISED, start.kit)
    }
}
