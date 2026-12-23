package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

/**
 * Tests for the optional device_name of POST /v1/auth/login. A name is checked as sent (at most 64 code
 * points before trimming, no control character, not blank) and stored trimmed on the session row it creates.
 * A refused name answers the one bad-request body, as the complete reset and the hand-off do for the same
 * refusal, with no session row. A wrong password or a pending account ignores the name.
 */
class AuthLoginDeviceNameTest {

    private lateinit var temp: TempDatabase
    private lateinit var accountStore: AccountStore
    private lateinit var tokenStore: TokenStore

    private val badRequestBody = """{"error":"bad_request","message":"Invalid request body"}"""
    private val wrongVerifierBody = """{"error":"unauthorized","message":"Invalid username or verifier"}"""

    @Before
    fun setUp() {
        temp = TestDatabases.openTemp()
        accountStore = AccountFixtures.newStore(temp)
        tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        runBlocking {
            accountStore.register("alice", AccountFixtures.salt(1), AccountFixtures.validKdf, 1, AccountFixtures.verifier(1))
        }
    }

    @After
    fun tearDown() {
        temp.close()
    }

    private fun verifierB64(seed: Int): String =
        Base64.getEncoder().encodeToString(AccountFixtures.verifierBytes(seed))

    private fun loginBody(extra: String): String =
        """{"username":"alice","auth_verifier":"${verifierB64(1)}"$extra}"""

    /** The names of every session row, oldest first; NULL reads as null. */
    private fun sessionNames(): List<String?> = runBlocking {
        temp.db.transaction<List<String?>> { connection ->
            connection.prepareStatement("SELECT device_name FROM tokens WHERE kind = 'session' ORDER BY id").use { statement ->
                statement.executeQuery().use { rows ->
                    val found = ArrayList<String?>()
                    while (rows.next()) found.add(rows.getString(1))
                    found
                }
            }
        }
    }

    /** Posts a login body and returns the status and the text of the answer. */
    private fun login(body: String): Pair<HttpStatusCode, String> = runBlocking {
        var status = HttpStatusCode.OK
        var text = ""
        testApplication {
            application { authLoginRoute(accountStore, tokenStore) }
            val response = client.post("/v1/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            status = response.status
            text = response.bodyAsText()
        }
        Pair(status, text)
    }

    @Test
    fun `login stores the device name on the session row`() {
        val (status, _) = login(loginBody(",\"device_name\":\"Pixel 8\""))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("one session row with the name", listOf<String?>("Pixel 8"), sessionNames())
    }

    @Test
    fun `login device name shows on the devices list of the new session`() = runBlocking<Unit> {
        var token = ""
        var devices = ""
        testApplication {
            application {
                authLoginRoute(accountStore, tokenStore)
                authDevicesRoute(tokenStore)
            }
            val answer = client.post("/v1/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(loginBody(",\"device_name\":\"Pixel 8\""))
            }
            assertEquals("login status", HttpStatusCode.OK, answer.status)
            token = Regex("\"token\":\"([^\"]+)\"").find(answer.bodyAsText())!!.groupValues[1]
            val list = client.get("/v1/auth/devices") {
                header("Authorization", "Bearer $token")
            }
            assertEquals("devices status", HttpStatusCode.OK, list.status)
            devices = list.bodyAsText()
        }
        assertTrue("the list shows the name: $devices", devices.contains("\"name\":\"Pixel 8\""))
    }

    @Test
    fun `login without a device name stores NULL`() {
        val (status, _) = login(loginBody(""))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("NULL name", listOf<String?>(null), sessionNames())
    }

    @Test
    fun `login with a null device name stores NULL and answers 200`() {
        val (status, _) = login(loginBody(",\"device_name\":null"))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("NULL name", listOf<String?>(null), sessionNames())
    }

    @Test
    fun `login accepts a device name of 64 code points`() {
        val name = "a".repeat(64)
        val (status, _) = login(loginBody(",\"device_name\":\"$name\""))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("the name stored whole", listOf<String?>(name), sessionNames())
    }

    @Test
    fun `login counts a device name in code points, so 64 emoji are accepted`() {
        val name = "\uD83D\uDE00".repeat(64)
        val (status, _) = login(loginBody(",\"device_name\":\"$name\""))
        assertEquals("64 code points are 128 UTF-16 units; the rule counts code points", HttpStatusCode.OK, status)
        assertEquals("the name stored whole", listOf<String?>(name), sessionNames())
    }

    @Test
    fun `login refuses a 65 code point device name with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"${"a".repeat(65)}\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses 65 raw code points with a space at one edge`() {
        val name = " " + "a".repeat(64)
        val (status, body) = login(loginBody(",\"device_name\":\"$name\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses 1000 leading spaces before a name with 400 and no session row`() {
        val name = " ".repeat(1000) + "Pixel"
        val (status, body) = login(loginBody(",\"device_name\":\"$name\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a device name with a control character with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"Pixel\\u00018\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a leading unit separator with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"\\u001fPixel\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a trailing unit separator with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"Pixel\\u001f\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a leading tab with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"\\tPixel\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a trailing newline with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"Pixel\\n\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a lone surrogate in the device name with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"Pixel\\ud800\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a number as device name with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":5"))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses an empty device name with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a third field with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"Pixel 8\",\"nickname\":\"x\""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login ignores the device name on a wrong password and makes no session row`() {
        val wrong = """{"username":"alice","auth_verifier":"${verifierB64(2)}","device_name":"Pixel 8"}"""
        val (status, body) = login(wrong)
        assertEquals("status", HttpStatusCode.Unauthorized, status)
        assertEquals("body", wrongVerifierBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login ignores the device name on a pending account and makes no session row`() {
        runBlocking {
            temp.db.transaction<Int> { connection ->
                connection.prepareStatement("UPDATE accounts SET reset_pending = 1").use { it.executeUpdate() }
            }
        }
        val (status, body) = login(loginBody(",\"device_name\":\"Pixel 8\""))
        assertEquals("status", HttpStatusCode.Unauthorized, status)
        assertEquals("body", wrongVerifierBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login refuses a blank device name of spaces with 400 and no session row`() {
        val (status, body) = login(loginBody(",\"device_name\":\"   \""))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", badRequestBody, body)
        assertEquals("no session row", emptyList<String?>(), sessionNames())
    }

    @Test
    fun `login trims surrounding spaces and stores the trimmed name`() {
        val (status, _) = login(loginBody(",\"device_name\":\"  Pixel 8  \""))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("the trimmed name stored", listOf<String?>("Pixel 8"), sessionNames())
    }

    @Test
    fun `login accepts 64 raw code points with a space at each edge and stores the trimmed name`() {
        val name = "a".repeat(62)
        val (status, _) = login(loginBody(",\"device_name\":\" $name \""))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("the trimmed name stored", listOf<String?>(name), sessionNames())
    }
}
