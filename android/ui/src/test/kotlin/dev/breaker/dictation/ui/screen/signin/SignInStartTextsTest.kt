package dev.breaker.dictation.ui.screen.signin

import dev.breaker.dictation.ui.render.buildSignInStart
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The sign-in start words, the server line, the node ids, and source-text checks of the host view.
 *
 * The host is an Android view and is not run here. Its source is read for three facts a change could
 * break: its parent class, the number of kit nodes it draws, and that the server address is read at
 * each drawing and never kept in a field.
 */
class SignInStartTextsTest {

    private val highestAscii = 127

    private fun joined(vararg pieces: String): String = pieces.joinToString("")

    private val bannedWords = listOf(
        joined("ar", "med"), joined("ser", "vice"), joined("re", "lay"), joined("ha", "ul"),
        joined("sent", "inel"), joined("gr", "ip"), joined("sli", "ce"), joined("coun", "cil"),
        joined("sub", "-agent"), joined("rea", "dback"), joined("rul", "ing"), joined("buil", "der"),
        joined("hand", "off"), joined("inject", "ion"), joined("it", "em"), joined("rou", "nd"),
        joined("ga", "te"), joined("verd", "ict"), joined("rul", "ed"), joined("lea", "d"),
        joined("review", "er"), joined("plan ", "file"),
    )

    private fun wordPattern(word: String) =
        Regex("(?<![A-Za-z0-9-])" + Regex.escape(word) + "(?![A-Za-z0-9-])", RegexOption.IGNORE_CASE)

    private val constants: Map<String, String> = mapOf(
        "ACTION" to SignInStartTexts.ACTION,
        "CANCEL" to SignInStartTexts.CANCEL,
        "HINT" to SignInStartTexts.HINT,
        "NO_SERVER_LINE" to SignInStartTexts.NO_SERVER_LINE,
        "OPENING" to SignInStartTexts.OPENING,
        "WAITING" to SignInStartTexts.WAITING,
        "REFUSED_NO_SERVER" to SignInStartTexts.REFUSED_NO_SERVER,
        "REFUSED_BAD_ADDRESS" to SignInStartTexts.REFUSED_BAD_ADDRESS,
        "RETURNED_NOT_FINISHED" to SignInStartTexts.RETURNED_NOT_FINISHED,
        "RETURNED_FINISHED" to SignInStartTexts.RETURNED_FINISHED,
        "SERVER_HINT_NO_ADDRESS" to SignInStartTexts.SERVER_HINT_NO_ADDRESS,
    )

    private fun breaks(named: Map<String, String>): List<String> = buildList<String> {
        for ((name, text) in named) {
            if (text.isBlank()) add("$name is blank")
            if (text.any { it.code > highestAscii }) add("$name has a character that is not ASCII")
            for (word in bannedWords) {
                if (wordPattern(word).containsMatchIn(text)) add("$name contains the word $word")
            }
        }
    }

    private fun hostSource(): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/SignInStartHostView.kt")
        assertTrue("the host source was not found at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    @Test
    fun `every sign-in text is plain ASCII and not blank and free of forbidden words`() {
        val serverLine = mapOf("serverLine" to SignInStartTexts.serverLine("http://192.0.2.10:8080"))
        assertEquals("problems in the texts", emptyList<String>(), breaks(constants + serverLine))
    }

    @Test
    fun `no sign-in text names a link and no sign-in text names a key or a code`() {
        for ((name, text) in constants) {
            assertTrue("$name names a link", !text.contains("://") && !text.contains("#"))
            assertTrue(
                "$name names a key or a code",
                !text.contains("app_key") && !text.contains("challenge") && !text.contains("code"),
            )
        }
    }

    @Test
    fun `each sign-in text reads exactly as the contract states it`() {
        assertEquals("Sign in with the website", SignInStartTexts.ACTION)
        assertEquals("Cancel", SignInStartTexts.CANCEL)
        assertEquals("You sign in on the website, then come back to Breaker.", SignInStartTexts.HINT)
        assertEquals("No server set", SignInStartTexts.NO_SERVER_LINE)
        assertEquals("Opening the browser", SignInStartTexts.OPENING)
        assertEquals("Waiting for the website", SignInStartTexts.WAITING)
        assertEquals("Set the server address first", SignInStartTexts.REFUSED_NO_SERVER)
        assertEquals("That server address cannot be opened", SignInStartTexts.REFUSED_BAD_ADDRESS)
        assertEquals("Back from the website. Sign-in is not finished yet.", SignInStartTexts.RETURNED_NOT_FINISHED)
        assertEquals("Signed in", SignInStartTexts.RETURNED_FINISHED)
        assertEquals("Set your server address in the rows above.", SignInStartTexts.SERVER_HINT_NO_ADDRESS)
    }

    @Test
    fun `the server line shows the address with its outer spaces removed`() {
        assertEquals("Server: http://192.0.2.10:8080", SignInStartTexts.serverLine("  http://192.0.2.10:8080  "))
        assertEquals("Server: https://sync.example.test/breaker", SignInStartTexts.serverLine("https://sync.example.test/breaker"))
    }

    @Test
    fun `a blank server address shows the no-server line`() {
        assertEquals(SignInStartTexts.NO_SERVER_LINE, SignInStartTexts.serverLine(""))
        assertEquals(SignInStartTexts.NO_SERVER_LINE, SignInStartTexts.serverLine("   "))
    }

    @Test
    fun `each state shows its own line and idle shows none`() {
        assertEquals(null, SignInStartTexts.stateLine(SignInStartState.Idle))
        assertEquals(SignInStartTexts.OPENING, SignInStartTexts.stateLine(SignInStartState.Opening))
        assertEquals(SignInStartTexts.WAITING, SignInStartTexts.stateLine(SignInStartState.Waiting))
        assertEquals(SignInStartTexts.REFUSED_NO_SERVER, SignInStartTexts.stateLine(SignInStartState.RefusedNoServer))
        assertEquals(SignInStartTexts.REFUSED_BAD_ADDRESS, SignInStartTexts.stateLine(SignInStartState.RefusedAddress))
        assertEquals(SignInStartTexts.RETURNED_NOT_FINISHED, SignInStartTexts.stateLine(SignInStartState.ReturnedNotFinished))
        assertEquals(SignInStartTexts.RETURNED_FINISHED, SignInStartTexts.stateLine(SignInStartState.ReturnedFinished))
    }

    @Test
    fun `the node ids name no link and no code`() {
        val ids = listOf(SignInStartNodeIds.START, SignInStartNodeIds.SERVER, SignInStartNodeIds.HINT, SignInStartNodeIds.HINT_SERVER, SignInStartNodeIds.STATE, SignInStartNodeIds.CANCEL)
        for (id in ids) {
            assertTrue("$id names a link or a code", !id.contains("link") && !id.contains("code"))
        }
        assertEquals("signin.start", SignInStartNodeIds.START)
    }

    @Test
    fun `the host view is a frame layout over the control and not a scroll view`() {
        val header = Regex("""\) : FrameLayout\(context\), SignInStartControl \{""")
        assertTrue("the host header is not a frame layout over the control", header.containsMatchIn(hostSource()))
    }

    @Test
    fun `the host draws exactly four labels and two actions`() {
        val source = hostSource()
        assertEquals("labels drawn by the host", 4, Regex("""\bLabel\(""").findAll(source).count())
        assertEquals("actions drawn by the host", 2, Regex("""\bAction\(""").findAll(source).count())
    }

    @Test
    fun `the server address is read at each drawing and never kept in a field`() {
        val source = hostSource()
        assertEquals("calls that read the server address", 1, Regex("""serverUrl\(\)""").findAll(source).count())
        assertTrue("the server address is copied into a field", !source.contains("= serverUrl()"))
    }

    @Test
    fun `the host passes the server address it reads to the builder and never the formatted line`() {
        val source = hostSource()
        val passes = Regex("""buildSignInStart\(handler\.current\(\),\s*serverUrl\(\)\)""")
        assertTrue("the host does not pass the address to the builder", passes.containsMatchIn(source))
        val formatted = passes.replace(source, "buildSignInStart(handler.current(), SignInStartTexts.serverLine(serverUrl()))")
        assertTrue("the formatted-line mutant must differ from the host", formatted != source)
        assertFalse("a host that passes the formatted line must fail the pin", passes.containsMatchIn(formatted))
    }

    @Test
    fun `the host draws again when it is attached and when it is asked to refresh`() {
        val source = hostSource()
        val attach = Regex("""override\s+fun\s+onAttachedToWindow\(\)\s*\{\s*super\.onAttachedToWindow\(\)\s*show\(\)\s*\}""")
        val refresh = Regex("""override\s+fun\s+refresh\(\)\s*\{\s*show\(\)\s*\}""")
        assertTrue("the host does not draw again when it is attached", attach.containsMatchIn(source))
        assertTrue("the host refresh does not draw the block again", refresh.containsMatchIn(source))
        val withoutAttach = attach.replace(source, "")
        val withoutRefresh = refresh.replace(source, "")
        assertTrue("the mutant without the attach override must differ from the host", withoutAttach != source)
        assertTrue("the mutant without the refresh override must differ from the host", withoutRefresh != source)
        assertFalse("the mutant without the attach override must fail the attach pin", attach.containsMatchIn(withoutAttach))
        assertFalse("the mutant without the refresh override must fail the refresh pin", refresh.containsMatchIn(withoutRefresh))
    }

    @Test
    fun `the host settles the state on the session before it draws and passes a cancel on`() {
        val source = hostSource()
        val settles = Regex("""private\s+fun\s+show\(\)\s*\{\s*handler\.settle\(sessionLive\(\)\)""")
        val cancels = Regex("""SignInStartNodeIds\.CANCEL\s*->\s*handler\.cancel\(\)""")
        assertTrue("the host does not settle the state before it draws", settles.containsMatchIn(source))
        assertTrue("the host does not pass a cancel on", cancels.containsMatchIn(source))
    }

    @Test
    fun `the cancel is drawn last and only while the website is awaited`() {
        for (state in listOf(SignInStartState.Idle, SignInStartState.Opening, SignInStartState.ReturnedNotFinished, SignInStartState.ReturnedFinished)) {
            val ids = buildSignInStart(state, "http://192.0.2.10:8080").children.filterIsInstance<Action>().map { it.id }
            assertEquals("the controls in $state", listOf(SignInStartNodeIds.START), ids)
        }
        val waiting = buildSignInStart(SignInStartState.Waiting, "http://192.0.2.10:8080").children
        assertEquals("the controls while waiting", listOf(SignInStartNodeIds.START, SignInStartNodeIds.CANCEL), waiting.filterIsInstance<Action>().map { it.id })
        val cancel = waiting.last() as Action
        assertEquals("the words of the cancel", SignInStartTexts.CANCEL, cancel.text)
        assertEquals("what the cancel reports", ScreenIntent.Setup(SignInStartNodeIds.CANCEL), cancel.intent)
        assertEquals("the look of the cancel", KitLook.OUTLINED, cancel.kit)
    }

    private fun drawnFor(address: String): List<Node> = buildSignInStart(SignInStartState.Idle, address).children

    private fun hintTextsFor(address: String): List<String> =
        drawnFor(address).filterIsInstance<Label>().filter { it.id == SignInStartNodeIds.HINT_SERVER }.map { it.text }

    @Test
    fun `the blank-address hint is drawn only when no server address is set`() {
        assertEquals("the hint for an empty address", listOf(SignInStartTexts.SERVER_HINT_NO_ADDRESS), hintTextsFor(""))
        assertEquals("the hint for a blank address", listOf(SignInStartTexts.SERVER_HINT_NO_ADDRESS), hintTextsFor("   "))
        assertEquals("no hint when an address is set", emptyList<String>(), hintTextsFor("http://192.0.2.10:8080"))
    }

    @Test
    fun `the blank-address hint is a label under the sign-in hint and the sign-in action is the only control`() {
        val drawn = drawnFor("")
        val hint = drawn.single { it.id == SignInStartNodeIds.HINT_SERVER }
        assertTrue("the hint must be a label, which carries no tap", hint is Label)
        assertEquals("the hint sits under the sign-in hint", SignInStartNodeIds.HINT, drawn[drawn.indexOf(hint) - 1].id)
        assertEquals("the only control is the sign-in action", listOf(SignInStartNodeIds.START), drawn.filterIsInstance<Action>().map { it.id })
    }
}
