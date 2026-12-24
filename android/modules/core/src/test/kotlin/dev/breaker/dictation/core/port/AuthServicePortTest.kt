package dev.breaker.dictation.core.port

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The auth port, exercised against a fake the way the auth module will write it. */
class AuthServicePortTest {
    @Test
    fun `an auth adapter can be written against the port`() {
        var stored: AuthSession? = null
        val service = object : AuthService {
            override fun register(username: String, password: CharArray): AuthSession {
                // The first account registered is an admin; the server decides.
                stored = AuthSession("u-1", username, "tok", UserRole.ADMIN, setOf(TokenScope.ADMIN), 1L)
                return stored!!
            }

            override fun login(username: String, password: CharArray): AuthSession {
                stored = AuthSession("u-2", username, "tok-2", UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L)
                return stored!!
            }

            override fun logout() {
                stored = null
            }

            override fun currentSession(): AuthSession? = stored
        }

        val first = service.register("first", "password".toCharArray())
        assertTrue(first.isAdmin)
        assertEquals(first, service.currentSession())

        val second = service.login("second", "password".toCharArray())
        assertEquals(UserRole.USER, second.role)
        assertTrue(!second.isAdmin)

        service.logout()
        assertNull(service.currentSession())
    }

    @Test
    fun `the auth port makes no logging call`() {
        val port = File("src/main/kotlin/dev/breaker/dictation/core/port/AuthService.kt")
        assertTrue("expected the auth port at ${port.absolutePath}", port.isFile)

        // Core has no logger, so the pin is the absence of any logging call in the file,
        // in the same line-by-line source-scan style as FrameworkFreeTest.
        val forbidden = listOf(
            Regex("""java\.util\.logging"""),
            Regex("""\bLogger\b"""),
            Regex("""\bLog\."""),
            Regex("""\bprintln\b"""),
            Regex("""System\.out"""),
        )
        val offenders = mutableListOf<String>()
        port.forEachLine { line ->
            forbidden.forEach { pattern ->
                if (pattern.containsMatchIn(line)) offenders += line.trim()
            }
        }
        assertTrue(
            "core has no logger; the auth port must not log — remove these lines:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun `register has one form, the user name and the password`() {
        val forms = AuthService::class.java.methods.filter { it.name == "register" }.map { it.parameterTypes.toList() }
        assertEquals(
            "a register form that takes more would ask every caller for it",
            listOf(listOf(String::class.java, CharArray::class.java)),
            forms,
        )
    }
}
