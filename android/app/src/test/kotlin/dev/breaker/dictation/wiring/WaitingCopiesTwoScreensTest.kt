package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.LostResultsNotAccepted
import dev.breaker.dictation.ui.ChangePasswordControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Two live screens over the one guard: the question stands on the first while the second changes the password. */
class WaitingCopiesTwoScreensTest {

    private val events = mutableListOf<String>()
    private val blocks = mutableListOf<() -> Unit>()
    private val sent = mutableListOf<String>()
    private val inFlight = ChangeInFlight()
    private var anyway: (() -> Unit)? = null

    private inner class Screen(private val name: String) : ChangePasswordControl {
        override fun refresh() = Unit
        override fun busy() = Unit
        override fun held() = Unit
        override fun wrongCurrent() = Unit
        override fun signInAgain() = Unit
        override fun done() {
            events += "$name done"
        }
        override fun failed(line: String?) {
            events += "$name failed:$line"
        }
        override fun askLostResults(lostResults: Int, anyway: () -> Unit, leave: () -> Unit) {
            events += "$name asked"
            this@WaitingCopiesTwoScreensTest.anyway = anyway
        }
    }

    /** One result cannot be saved for the first password; the second goes through. */
    private val changer = object : PasswordChanger {
        override fun change(current: CharArray, replacement: CharArray): Int? = changeAccepting(current, replacement, 0)

        override fun changeAccepting(current: CharArray, replacement: CharArray, acceptedLosses: Int): Int? {
            val password = String(replacement)
            sent += "$password/$acceptedLosses"
            if (password == "first" && acceptedLosses < 1) throw LostResultsNotAccepted(1)
            return 2
        }
    }

    private fun handlerOf(name: String) = ChangePasswordSubmitHandler(
        changer,
        finish = {},
        main = object : MainPost {
            override fun post(block: () -> Unit) = block()
        },
        background = object : Background {
            override fun submit(block: () -> Unit) {
                blocks += block
            }
        },
        inFlight = inFlight,
    ).apply { control = Screen(name) }

    @Test
    fun `an anyway while the change of another screen runs sends nothing and says so`() {
        val one = handlerOf("one")
        val two = handlerOf("two")
        one.submit("old".toCharArray(), "first".toCharArray())
        blocks.removeAt(0).invoke()
        two.submit("old".toCharArray(), "second".toCharArray())
        anyway!!()

        assertEquals("only the change of the second screen may wait to run", 1, blocks.size)
        blocks.removeAt(0).invoke()
        assertFalse("the guard is free after the one run", inFlight.going)
        anyway!!()
        assertEquals("an anyway after the refusal runs nothing", 0, blocks.size)
        assertEquals(listOf("first/0", "second/0"), sent)
        assertEquals(
            listOf(
                "one asked",
                "one failed:Another password change is still running. Wait a moment, then try again.",
                "two done",
            ),
            events,
        )
    }
}
