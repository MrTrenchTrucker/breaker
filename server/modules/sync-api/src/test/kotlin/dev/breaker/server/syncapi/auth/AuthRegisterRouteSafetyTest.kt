package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Collections
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The secret values of a register body stay out of the output, the log and every answer of the route. */
internal class AuthRegisterRouteSafetyTest : TempDatabaseTest() {

    private class Answer(val status: HttpStatusCode, val body: String)

    private lateinit var temp: TempDatabase
    private lateinit var store: AccountStore

    private val saltBytes = ByteArray(16) { index -> (index * 11 + 5).toByte() }
    private val verifierBytes = ByteArray(32) { index -> (index * 13 + 7).toByte() }
    private val shortVerifier = b64(ByteArray(31) { index -> (index * 17 + 9).toByte() })
    private val brokenSalt = "SafetyTestSalt!!"
    private val sentCode = "SafetyTestValue_" + "k".repeat(27)

    @Before
    fun setUp() {
        temp = openTemp()
        store = AccountFixtures.newStore(temp)
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun bodyOf(
        username: String,
        iterations: Int = 3,
        salt: String = b64(saltBytes),
        verifier: String = b64(verifierBytes),
    ): String =
        """{"username":"$username","salt":"$salt","kdf_params":{"memory_kib":65536,"iterations":$iterations,"parallelism":1},"kdf_version":1,"auth_verifier":"$verifier","install_code":"$sentCode"}"""

    private fun register(body: String): Answer {
        var answer: Answer? = null
        runBlocking {
            testApplication {
                application { routing { authRegisterRoute(store) } }
                val response = client.post("/v1/auth/register") {
                    setBody(body)
                    contentType(ContentType.Application.Json)
                }
                answer = Answer(response.status, response.bodyAsText())
            }
        }
        return checkNotNull(answer) { "sync-api test: the register route gave no answer" }
    }

    private fun runSql(sql: String) {
        inTransaction(temp) { connection -> connection.createStatement().use { statement -> statement.executeUpdate(sql) } }
    }

    /** Runs [block] with both standard streams and the root logger captured, puts them back, and returns everything written. */
    private fun captured(block: () -> Unit): String {
        val originalOut = System.out
        val originalErr = System.err
        val buffer = ByteArrayOutputStream()
        val capture = PrintStream(buffer, true, StandardCharsets.ISO_8859_1.name())
        val records = Collections.synchronizedList(ArrayList<String>())
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records.add("${record.message} ${record.parameters?.joinToString()} ${record.thrown?.stackTraceToString()}")
            }

            override fun flush() {}

            override fun close() {}
        }
        val root = Logger.getLogger("")
        val originalLevel = root.level
        try {
            System.setOut(capture)
            System.setErr(capture)
            root.level = Level.ALL
            root.addHandler(handler)
            block()
        } finally {
            root.removeHandler(handler)
            root.level = originalLevel
            System.setOut(originalOut)
            System.setErr(originalErr)
            capture.flush()
        }
        return buffer.toString(StandardCharsets.ISO_8859_1.name()) + records.joinToString("\n", prefix = "\n")
    }

    @Test
    fun `no output, log record or answer holds a value of the register body`() {
        val answers = ArrayList<Answer>()
        val written = captured {
            System.out.println("sync-api capture check out")
            System.err.println("sync-api capture check err")
            Logger.getLogger("sync-api-capture-check").info("sync-api capture check log")
            runSql("CREATE TRIGGER forced_insert_failure BEFORE INSERT ON accounts BEGIN SELECT RAISE(ABORT, 'forced'); END")
            answers.add(register(bodyOf("alice")))
            runSql("DROP TRIGGER forced_insert_failure")
            answers.add(register(bodyOf("alice", iterations = 2)))
            answers.add(register(bodyOf("alice", salt = brokenSalt)))
            answers.add(register(bodyOf("alice", verifier = shortVerifier)))
            answers.add(register(bodyOf("alice")))
            answers.add(register(bodyOf("bob")))
            runBlocking { store.settings.setRegistrationOpenEnabled(true) }
            answers.add(register(bodyOf("alice")))
        }
        val expected = listOf(
            HttpStatusCode.ServiceUnavailable, HttpStatusCode.BadRequest, HttpStatusCode.BadRequest, HttpStatusCode.BadRequest,
            HttpStatusCode.Created, HttpStatusCode.Forbidden, HttpStatusCode.Conflict,
        )
        assertEquals("sync-api: statuses of the seven requests", expected, answers.map { answer -> answer.status })
        for (line in listOf("out", "err", "log")) {
            assertTrue("sync-api: the capture missed $line", written.contains("sync-api capture check $line"))
        }
        val values = listOf(
            b64(saltBytes), String(saltBytes, StandardCharsets.ISO_8859_1),
            b64(verifierBytes), String(verifierBytes, StandardCharsets.ISO_8859_1),
            brokenSalt, shortVerifier, sentCode,
        )
        for (value in values) {
            assertFalse("sync-api: the output or the log holds a value of the body", written.contains(value))
            for (answer in answers) {
                assertFalse("sync-api: the ${answer.status} answer holds a value of the body", answer.body.contains(value))
            }
        }
    }
}
