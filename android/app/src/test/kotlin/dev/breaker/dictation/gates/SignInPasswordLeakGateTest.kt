package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sign-in wiring takes the typed password as an array, hands it to the service and zeroes it.
 * It may not log it, print it, make text of it, copy it or keep it: a text cannot be zeroed, and a
 * copy is an array nobody zeroes. A scope call on it hands it on under another name, so none may
 * stand there. The rule reads the wiring file without comments and literal text, line by line, and
 * each token is shown to fire on a planted line.
 */
internal class SignInPasswordLeakGateTest {

    private val file: String = "kotlin/dev/breaker/dictation/wiring/SignInHostWiring.kt"

    private val passwordWord: Regex = Regex("""\bpassword\b""")

    /** The line behind which the plants go, as the wiring file writes it. */
    private val registerLine: String =
        "                if (register) authService.register(username, password) else authService.login(username, password)\n"

    /** One way the password could leave or stay, with a line that does it. */
    private class LeakToken(val name: String, val pattern: Regex, val planted: String)

    private val leakTokens: List<LeakToken> = listOf(
        LeakToken("a Log call", Regex("""\bLog\s*\.\s*\w+\s*\("""), "Log.d(TAG, \"value \" + password)"),
        LeakToken("println", Regex("""\bprintln\s*\("""), "println(password)"),
        LeakToken("print", Regex("""\bprint\s*\("""), "print(password)"),
        LeakToken("System out or err", Regex("""\bSystem\s*\.\s*(out|err)\b"""), "System.err.write(password.size)"),
        LeakToken("toString", Regex("""\.\s*toString\s*\("""), "check(password.toString().isEmpty())"),
        LeakToken("concatToString", Regex("""\.\s*concatToString\s*\("""), "check(password.concatToString().isEmpty())"),
        LeakToken("a String made of it", Regex("""\bString\s*\("""), "val shown = String(password)"),
        LeakToken("a throw", Regex("""\bthrow\b"""), "throw IllegalStateException(\"value \" + password)"),
        LeakToken("a copy", Regex("""\bcopyOf\s*\("""), "check(password.copyOf().isEmpty())"),
        LeakToken("a hand-over by also", Regex("""\bpassword\s*\.\s*also\b"""), "password.also { held = it }"),
        LeakToken("a hand-over by let", Regex("""\bpassword\s*\.\s*let\b"""), "password.let { held = it }"),
        LeakToken("a hand-over by apply", Regex("""\bpassword\s*\.\s*apply\b"""), "password.apply { held = this }"),
        LeakToken("a hand-over by run", Regex("""\bpassword\s*\.\s*run\b"""), "password.run { held = this }"),
        LeakToken("a value put into it", Regex("""\bpassword\s*=(?!=)"""), "this.password = held"),
        LeakToken("a name it is kept under", Regex("""(?<![=!<>])=\s*password\b"""), "held = password"),
    )

    /** The names of the tokens that stand on a line with the password in [code]. */
    private fun leaksIn(code: String): List<String> {
        val lines: List<String> = code.lines().filter { passwordWord.containsMatchIn(it) }
        return leakTokens.filter { token -> lines.any { token.pattern.containsMatchIn(it) } }.map { it.name }
    }

    /** The code of the wiring file, with the register line replaced by [new] when it is given. */
    private fun codeOf(new: String? = null): String {
        val raw: String = AppSourceFiles.mainFile(file)
        if (new == null) return AppSourceFiles.strip(raw).code
        assertEquals("app: the register line must stand in the wiring file once", 2, raw.split(registerLine).size)
        return AppSourceFiles.strip(raw.replace(registerLine, new)).code
    }

    @Test
    fun `the sign-in wiring makes no text of the password and keeps it nowhere`() {
        val code: String = codeOf()
        assertTrue("app: the scan does not see the password zeroed, so it reads nothing", code.contains("password.fill("))
        assertEquals("app: the sign-in wiring leaks the typed password", emptyList<String>(), leaksIn(code))
    }

    @Test
    fun `each password rule fires on its planted edit`() {
        for (token in leakTokens) {
            val found: List<String> = leaksIn(codeOf(registerLine + "                " + token.planted + "\n"))
            assertTrue("app: '${token.planted}' must be reported as ${token.name}, got $found", token.name in found)
        }
    }

    @Test
    fun `a register call wrapped over lines stays quiet`() {
        val wrapped: String =
            "                if (register) {\n" +
                "                    authService.register(\n" +
                "                        username,\n" +
                "                        password,\n" +
                "                    )\n" +
                "                } else {\n" +
                "                    authService.login(username, password)\n" +
                "                }\n"
        assertEquals("app: a wrapped call is no leak", emptyList<String>(), leaksIn(codeOf(wrapped)))
    }
}
