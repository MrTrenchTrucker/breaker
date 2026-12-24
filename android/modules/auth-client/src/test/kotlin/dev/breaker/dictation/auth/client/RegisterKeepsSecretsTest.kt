package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.KdfRefusal
import dev.breaker.dictation.core.model.KdfRefused
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a register must keep to itself: the password, the auth verifier, the key bytes and the
 * token. The stored record, every text a failure can print and the encoder source are read here,
 * because each of them outlives the call or can end in a log.
 */
class RegisterKeepsSecretsTest {
    private val verifierText = base64Of(FAKE_VERIFIER_BYTES)

    /** The token the refusing vault case is answered with, long enough not to stand in a text by chance. */
    private val refusedToken = "tok-secret-88"

    private val printCall = Regex(
        """\b(println|print|printf|printStackTrace)\s*\(|\bLog\.|\bLogger\b|\bTimber\b""" +
            """|\bSystem\.(out|err)\b|java\.util\.logging""",
    )

    @Test
    fun `a register stores a record with no password, no verifier and no key bytes`() {
        val rig = Rig()
        rig.http.answer(201)
        rig.answerLoginOk()
        rig.service().register("ada", testPassword())

        val stored = rig.vault.stored
        assertNotNull("a good register must store a record, or there is nothing to read", stored)
        val record = stored.orEmpty()
        assertTrue("the record must hold the token, or it is not the session record", record.contains("tok-1"))
        assertFalse("the stored record carries the password", record.contains(TEST_PHRASE_TEXT))
        assertFalse("the stored record carries the verifier", record.contains(verifierText))
        assertFalse("the stored record carries the key bytes", record.contains(base64Of(FAKE_KEK_BYTES)))
    }

    @Test
    fun `a failed register keeps the password, the verifier and the token out of every thrown text`() {
        val texts = mutableListOf<String>()

        fun attempt(scenario: String, rig: Rig, username: String = "ada", phrase: String = TEST_PHRASE_TEXT) {
            val text = thrownText(scenario) { rig.service().register(username, phrase.toCharArray()) }
            assertFalse("$scenario: a thrown text carries the password", text.contains(phrase))
            texts += text
        }

        val address = Rig()
        address.base = "ftp://box.example"
        attempt("a server address that is not http or https", address)
        attempt("a blank username", Rig(), username = "")
        attempt("a password under twelve characters", Rig(), phrase = "short-phras")

        for (status in listOf(400, 409, 429, 500)) {
            val rig = Rig()
            rig.http.answer(status)
            attempt("a register answered with $status", rig)
        }
        val undecodable = Rig()
        undecodable.http.answer(200, "not json")
        attempt("a register answered with a body that is not json", undecodable)

        val unreachable = Rig()
        unreachable.http.failWith(IOException("fake connection refused"))
        attempt("an unreachable server", unreachable)

        val derivation = Rig()
        derivation.keys.refusal = KdfRefused(KdfRefusal.MEMORY_ABOVE_CEILING)
        attempt("a key derivation that refuses", derivation)

        val vaultRefusal = Rig()
        vaultRefusal.vault.saveFailure = FakeVaultRefusal()
        vaultRefusal.http.answer(201)
        vaultRefusal.answerLoginOk(bearer = refusedToken)
        vaultRefusal.http.answer(200)
        attempt("a vault that refuses the save", vaultRefusal)

        assertEquals("every scenario must be exercised", 11, texts.size)
        for (text in texts) {
            assertFalse("a thrown text carries the verifier: $text", text.contains(verifierText))
            assertFalse("a thrown text carries the token: $text", text.contains(refusedToken))
        }
    }

    @Test
    fun `the register encoder holds no log or print call`() {
        val file = File("src/main/kotlin/dev/breaker/dictation/auth/client/RequestEncoder.kt")
        assertTrue("the encoder source must exist and be scanned: ${file.absolutePath}", file.isFile)
        val code = codeOf(file.readText())
        assertTrue("the scan must see the register encoder", code.contains("fun encodeRegister("))
        val found = printCall.findAll(code).map { it.value }.toList()
        assertTrue("a log or print call appears in the encoder: $found", found.isEmpty())
    }

    @Test
    fun `the encoder scan fires on planted calls and ignores comments and strings`() {
        assertTrue(printCall.containsMatchIn(codeOf("fun f() { println(\"x\") }")))
        assertTrue(printCall.containsMatchIn(codeOf("fun f() { print(x) }")))
        assertTrue(printCall.containsMatchIn(codeOf("fun f() { Log.d(\"tag\", x) }")))
        assertTrue(printCall.containsMatchIn(codeOf("fun f() { System.err.println(x) }")))
        assertTrue(printCall.containsMatchIn(codeOf("val l = Logger.getLogger(\"x\")")))
        assertFalse("a comment was flagged", printCall.containsMatchIn(codeOf("// println(\"x\") and Log.d here")))
        assertFalse("a string was flagged", printCall.containsMatchIn(codeOf("val label = \"print(x) and Log.d\"")))
    }

    @Test
    fun `after a refused register the password array is all zeros`() {
        val taken = Rig()
        taken.http.answer(409)
        val takenPassword = testPassword()
        val refused = assertThrows(AuthFailure::class.java) { taken.service().register("ada", takenPassword) }
        assertEquals(AuthFailureReason.USERNAME_TAKEN, refused.reason)
        assertFalse("the password was not wiped after the server refused", takenPassword.any { it != '\u0000' })

        val unsent = Rig()
        unsent.base = "ftp://box.example"
        val unsentPassword = testPassword()
        val early = assertThrows(AuthFailure::class.java) { unsent.service().register("ada", unsentPassword) }
        assertEquals(AuthFailureReason.BAD_SERVER_ADDRESS, early.reason)
        assertEquals("a bad address must stop the call before the network", 0, unsent.http.requests.size)
        assertNull("a register that sent nothing must store nothing", unsent.vault.stored)
        assertFalse("the password was not wiped before the network", unsentPassword.any { it != '\u0000' })
    }

    @Test(timeout = 10_000)
    fun `a logout made from inside the register request on the same thread completes`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        val service = rig.service()
        rig.http.beforeSend = { request ->
            if (request.url == REGISTER_URL) service.logout()
        }
        // The fake takes its answers nested-first: the logout inside the register request gets the
        // first one, so its 200 is queued before the 201 of the register itself.
        rig.http.answer(200)
        rig.http.answer(201)
        rig.answerLoginOk(bearer = "tok-register")
        val session = service.register("ada", testPassword())
        assertEquals("tok-register", session.token)
        assertEquals(
            "register must hold the one reentrant lock",
            listOf(REGISTER_URL, LOGOUT_URL, LOGIN_URL),
            rig.http.requests.map { it.url },
        )
        assertEquals(SessionRecord.encode(session, BASE_URL), rig.vault.stored)
    }

    /** Every text of what [block] throws: its own, then its causes and suppressed failures. */
    private fun thrownText(scenario: String, block: () -> Unit): String {
        val thrown = runCatching(block).exceptionOrNull()
            ?: throw AssertionError("the scenario must throw: $scenario")
        return textsOf(thrown)
    }

    private fun textsOf(thrown: Throwable): String {
        val out = StringBuilder()
        var current: Throwable? = thrown
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            out.append(current.toString()).append('\n')
            out.append(current.message.orEmpty()).append('\n')
            for (suppressed in current.suppressed) out.append(textsOf(suppressed))
            current = current.cause
        }
        return out.toString()
    }
}

/**
 * The text of [source] with comments and string or char literals blanked out, so a scan reads code
 * only. A literal ends at its quote or at a line break.
 */
private fun codeOf(source: String): String {
    val out = StringBuilder(source.length)
    var i = 0
    while (i < source.length) {
        val c = source[i]
        val next = source.getOrElse(i + 1) { ' ' }
        when {
            c == '/' && next == '/' -> {
                while (i < source.length && source[i] != '\n') i++
            }
            c == '/' && next == '*' -> {
                val end = source.indexOf("*/", i + 2)
                i = if (end < 0) source.length else end + 2
                out.append(' ')
            }
            c == '"' || c == '\'' -> {
                i = endOfLiteral(source, i)
                out.append(' ')
            }
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}

/** The index just past the literal that opens at [start]. */
private fun endOfLiteral(source: String, start: Int): Int {
    val quote = source[start]
    var i = start + 1
    while (i < source.length && source[i] != quote && source[i] != '\n') {
        i += if (source[i] == '\\') 2 else 1
    }
    return if (i < source.length && source[i] == quote) i + 1 else minOf(i, source.length)
}
