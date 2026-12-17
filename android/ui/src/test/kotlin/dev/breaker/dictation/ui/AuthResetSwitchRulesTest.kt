package dev.breaker.dictation.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The reset switch on the sign-in view, pinned as text: the view names the switch interface and
 * holds a nullable callback, the switch is added once and only under its flag, the flag is set only
 * while the callback is set, and a tap on the switch reaches the callback. Each rule is a function
 * over the source text that returns named problems. It runs on an edited copy of the real file
 * first, so a rule that cannot fire is reported, and then on the real file, where it must be quiet.
 */
class AuthResetSwitchRulesTest {

    private val host = sourceOf("AuthHostView.kt")

    private fun sourceOf(name: String): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render", name)
        assertTrue("reset switch: the source was not found at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    /** [text] with comments removed and string literals blanked, and every run of spaces made one. */
    private fun codeOf(text: String): String =
        STRING_OR_COMMENT.replace(text) { m -> if (m.value.startsWith("/")) "" else "\"\"" }
            .replace(SPACES, " ")

    /** The code of the member that opens with [header], up to its first closing brace; empty when absent. */
    private fun bodyOf(code: String, header: String): String {
        val start = code.indexOf(header)
        return if (start < 0) "" else code.substring(start).substringBefore("}")
    }

    private fun count(code: String, part: String): Int = Regex(Regex.escape(part)).findAll(code).count()

    /** [text] with [old] replaced by [new]; fails by name when [old] is not exactly once in [text]. */
    private fun replaceOnce(text: String, old: String, new: String): String {
        val hits = Regex(Regex.escape(old)).findAll(text).count()
        assertTrue("reset switch: not exactly once: $old", hits == 1)
        return text.replace(old, new)
    }

    private fun assertFires(what: String, problems: List<String>, part: String) =
        assertTrue(
            "reset switch: $what must be reported with '$part', got $problems",
            problems.any { it.contains(part) },
        )

    private fun assertQuiet(what: String, problems: List<String>) =
        assertEquals("reset switch: $what must not be reported", emptyList<String>(), problems)

    /** The named problems with the reset switch in [text]; an empty list means every rule holds. */
    private fun switchProblemsIn(text: String): List<String> {
        val code = codeOf(text)
        val flag = bodyOf(code, "if (showReset) {")
        val actionAdds = count(code, "add(Action(AuthNodeIds.FACE_COMPLETERESET")
        return listOfNotNull(
            "the view does not name the reset switch interface".takeUnless {
                code.contains("ScrollView(context), AuthControl, CompleteResetSwitch {")
            },
            "the reset callback is not a nullable property with a null default".takeUnless {
                code.contains("override var onCompleteReset: (() -> Unit)? = null")
            },
            "the switch is not shown only while the callback is set".takeUnless {
                code.contains("bottomSegment(state, showReset = onCompleteReset != null)")
            },
            "the reset action is not added once, under the flag".takeUnless {
                actionAdds == 1 && flag.contains("add(Action(AuthNodeIds.FACE_COMPLETERESET, CompleteResetTexts.TITLE")
            },
            "a tap on the reset switch is not routed to the callback".takeUnless {
                count(code, "AuthNodeIds.FACE_COMPLETERESET -> onCompleteReset?.invoke()") == 1
            },
        )
    }

    @Test
    fun `the real host meets every reset switch rule`() {
        assertQuiet("the real host", switchProblemsIn(host))
    }

    @Test
    fun `a host that does not name the reset switch interface is reported`() {
        val unnamed = replaceOnce(host, "AuthControl, CompleteResetSwitch {", "AuthControl {")
        assertFires("no interface name", switchProblemsIn(unnamed), "does not name the reset switch interface")
    }

    @Test
    fun `a reset callback that is not nullable is reported`() {
        val plain = replaceOnce(
            host,
            "override var onCompleteReset: (() -> Unit)? = null",
            "override var onCompleteReset: (() -> Unit) = {}",
        )
        assertFires("a non-null callback", switchProblemsIn(plain), "nullable property")
    }

    @Test
    fun `a switch shown while the callback is null is reported`() {
        val always = replaceOnce(host, "showReset = onCompleteReset != null)", "showReset = true)")
        assertFires("always shown", switchProblemsIn(always), "shown only while the callback is set")
    }

    @Test
    fun `a switch that is never added is reported`() {
        val never = replaceOnce(host, "if (showReset) {", "if (false) {")
        assertFires("never added", switchProblemsIn(never), "added once, under the flag")
        val unset = replaceOnce(host, "showReset = onCompleteReset != null)", "showReset = false)")
        assertFires("never shown", switchProblemsIn(unset), "shown only while the callback is set")
    }

    @Test
    fun `a tap on the reset switch that is not routed is reported`() {
        val unrouted = replaceOnce(
            host,
            "AuthNodeIds.FACE_COMPLETERESET -> onCompleteReset?.invoke()",
            "AuthNodeIds.FACE_COMPLETERESET -> Unit",
        )
        assertFires("no route", switchProblemsIn(unrouted), "routed to the callback")
    }

    private companion object {
        /** A comment, or a string literal as it is written. */
        val STRING_OR_COMMENT = Regex("//[^\\n]*|/\\*[\\s\\S]*?\\*/|\"(?:\\\\.|[^\"\\\\\\n])*\"")
        val SPACES = Regex("""\s+""")
    }
}
