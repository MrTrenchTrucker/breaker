package dev.breaker.server.syncapi.auth
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import dev.breaker.server.syncapi.transcriptions.formatInstantMs
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.Duration
internal class AuthDevicesRouteTest : TempDatabaseTest() {
    private lateinit var temp: TempDatabase
    private lateinit var tokenStore: TokenStore
    private val clock = MutableClock(TokenFixtures.START)
    @Before
    fun setUp() {
        temp = openTemp()
        tokenStore = TokenFixtures.tokenStore(temp, clock)
    }
    private fun account(): Long = TokenFixtures.register(temp, "alice", 1).accountId
    private fun bearer(text: String): String = "Bearer $text"
    private val startText = formatInstantMs(TokenFixtures.START.toEpochMilli())
    private fun row(id: Long, current: Boolean, seen: String, created: String = startText): String =
        "{\"id\":$id,\"name\":null,\"last_seen\":\"$seen\",\"created_at\":\"$created\",\"current\":$current}"

    private fun insertRow(accountId: Long, createdMs: Long, expiresMs: Long?): Long = runBlocking {
        inTransaction(temp) { connection ->
            connection.prepareStatement(
                "INSERT INTO tokens (account_id, kind, scope, label, token_hash, " +
                    "created_at_ms, expires_at_ms, device_name) " +
                    "VALUES (?, 'session', NULL, NULL, ?, ?, ?, NULL)",
            ).use { statement ->
                statement.setLong(1, accountId)
                statement.setBytes(2, ByteArray(32))
                statement.setLong(3, createdMs)
                if (expiresMs == null) statement.setNull(4, java.sql.Types.BIGINT)
                else statement.setLong(4, expiresMs)
                statement.executeUpdate()
                connection.createStatement().use { query ->
                    query.executeQuery("SELECT last_insert_rowid()").use { rows ->
                        check(rows.next()) { "sync-api test: row id missing" }
                        rows.getLong(1)
                    }
                }
            }
        }
    }

    private fun expectBody(expected: String, authorization: String?) {
        val (status, body) = devices(authorization)
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("body", expected, body)
    }

    private fun devices(authorization: String?): Pair<HttpStatusCode, String> = runBlocking {
        var status = HttpStatusCode.OK
        var text = ""
        testApplication {
            application { authDevicesRoute(tokenStore) }
            val response = client.get("/v1/auth/devices") {
                if (authorization != null) header(HttpHeaders.Authorization, authorization)
            }
            status = response.status
            text = response.bodyAsText()
        }
        Pair(status, text)
    }

    private fun rename(deviceId: Long, name: String, authorization: String): Pair<HttpStatusCode, String> = runBlocking {
        var status = HttpStatusCode.OK
        var text = ""
        testApplication {
            application { authDevicesRoute(tokenStore) }
            val response = client.put("/v1/auth/devices/$deviceId") {
                header(HttpHeaders.Authorization, authorization)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("{\"name\":\"$name\"}")
            }
            status = response.status
            text = response.bodyAsText()
        }
        Pair(status, text)
    }

    private fun renameAtPath(idText: String, bodyText: String, authorization: String): Pair<HttpStatusCode, String> = runBlocking {
        var status = HttpStatusCode.OK
        var text = ""
        testApplication {
            application { authDevicesRoute(tokenStore) }
            val response = client.put("/v1/auth/devices/$idText") {
                header(HttpHeaders.Authorization, authorization)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(bodyText)
            }
            status = response.status
            text = response.bodyAsText()
        }
        Pair(status, text)
    }

    private fun renameRaw(deviceId: Long, bodyText: String, authorization: String): Pair<HttpStatusCode, String> = runBlocking {
        var status = HttpStatusCode.OK
        var text = ""
        testApplication {
            application { authDevicesRoute(tokenStore) }
            val response = client.put("/v1/auth/devices/$deviceId") {
                header(HttpHeaders.Authorization, authorization)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(bodyText)
            }
            status = response.status
            text = response.bodyAsText()
        }
        Pair(status, text)
    }

    @Test
    fun `rename 204 on a live own session`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val (status, body) = rename(session.tokenId, "new name", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.NoContent, status)
        assertEquals("body empty", "", body)
        val sessions = runBlocking { tokenStore.deviceSessions(accountId) }
        val renamed = sessions.find { it.id == session.tokenId }
        assertNotNull("session still exists", renamed)
        assertEquals("device_name updated", "new name", renamed!!.name)
    }

    @Test
    fun `rename 204 on the calling device does not kill the token`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val (status, body) = rename(session.tokenId, "self rename", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.NoContent, status)
        val resolved = runBlocking { tokenStore.resolve(session.secret.reveal()) }
        assertNotNull("token still resolves after self rename", resolved)
    }

    @Test
    fun `rename 404 on bad id unknown id foreign id agent id revoked id expired id cap id`() {
        val alice = account()
        val bob = TokenFixtures.register(temp, "bob", 2).accountId
        clock.set(TokenFixtures.START)
        val live = SyncRouteTestSupport.issuedSession(tokenStore, alice)
        val revoked = SyncRouteTestSupport.issuedSession(tokenStore, alice)
        runBlocking { tokenStore.revokeSession(revoked.tokenId) }
        val expired = SyncRouteTestSupport.issuedSession(tokenStore, alice)
        TokenFixtures.expireSession(temp, expired.tokenId)
        val created = TokenFixtures.START.toEpochMilli()
        val tooLate = created + Duration.ofDays(180).toMillis() + 1
        val capId = insertRow(alice, created, tooLate)

        val cases: List<Long> = listOf(
            -1L, 999999L, revoked.tokenId, expired.tokenId, capId,
            SyncRouteTestSupport.issuedSession(tokenStore, bob).tokenId
        )
        for (id in cases) {
            val (status, body) = rename(id, "x", bearer(live.secret.reveal()))
            assertEquals("id $id status", HttpStatusCode.NotFound, status)
            assertEquals("id $id body", NOT_FOUND_BODY, body)
        }
    }

    @Test
    fun `rename 400 on malformed body not json extra keys missing name non-string name empty string`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val auth = bearer(session.secret.reveal())
        val badBodies = listOf(
            "not json",
            "{\"name\":\"x\",\"extra\":1}",
            "{}",
            "{\"name\":123}",
            "{\"name\":\"\"}",
            "{\"name\":\"   \"}",
            "{\"name\":\"a\\u0000\"}",
            "{\"name\":\"a\\uD800\"}",
            "{\"name\":\"a\\uDFFF\"}"
        )
        for (badBody in badBodies) {
            val (status, resp) = renameRaw(session.tokenId, badBody, auth)
            assertEquals("body $badBody status", HttpStatusCode.BadRequest, status)
            assertEquals("body $badBody body", BAD_NAME_BODY, resp)
        }
    }

    @Test
    fun `rename 400 on name longer than 64 code points`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val longName = "x".repeat(65)
        val (status, body) = rename(session.tokenId, longName, bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", BAD_NAME_BODY, body)
    }

    @Test
    fun `rename 400 on a leading unit separator and renames nothing`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val (status, body) = renameRaw(session.tokenId, """{"name":"\u001fPixel"}""", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.BadRequest, status)
        assertEquals("body", BAD_NAME_BODY, body)
        val stored = runBlocking { tokenStore.deviceSessions(accountId) }.find { it.id == session.tokenId }
        assertNull("a refused name renamed nothing", stored!!.name)
    }

    @Test
    fun `rename 404 on an agent token row of the same account`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val agent = SyncRouteTestSupport.issuedAgent(tokenStore, accountId)
        val (status, body) = rename(agent.tokenId, "x", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.NotFound, status)
        assertEquals("body", NOT_FOUND_BODY, body)
    }

    @Test
    fun `rename 404 on an id that is not plain decimal digits even when its number is a live session`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        for (idText in listOf("+${session.tokenId}", "${session.tokenId}x")) {
            val (status, body) = renameAtPath(idText, """{"name":"x"}""", bearer(session.secret.reveal()))
            assertEquals("status for $idText", HttpStatusCode.NotFound, status)
            assertEquals("body for $idText", NOT_FOUND_BODY, body)
        }
        val stored = runBlocking { tokenStore.deviceSessions(accountId) }.find { it.id == session.tokenId }
        assertNull("a refused id renamed nothing", stored!!.name)
    }

    @Test
    fun `rename 413 on body over 4096 bytes`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val hugeName = "x".repeat(5000)
        val bodyText = "{\"name\":\"$hugeName\"}"
        val (status, resp) = renameRaw(session.tokenId, bodyText, bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.PayloadTooLarge, status)
        assertEquals("body", "{\"error\":\"payload_too_large\",\"message\":\"Request body exceeds maximum allowed size\"}", resp)
    }

    @Test
    fun `rename keeps a comma in the name`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val (status, _) = renameRaw(session.tokenId, """{"name":"a, b"}""", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.NoContent, status)
        val stored = runBlocking { tokenStore.deviceSessions(accountId) }.find { it.id == session.tokenId }
        assertNotNull("session still exists", stored)
        assertEquals("device_name stored whole", "a, b", stored!!.name)
    }

    @Test
    fun `rename round-trips an escaped quote in the name`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val (status, _) = renameRaw(session.tokenId, """{"name":"say \"hi\""}""", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.NoContent, status)
        val stored = runBlocking { tokenStore.deviceSessions(accountId) }.find { it.id == session.tokenId }
        assertNotNull("session still exists", stored)
        assertEquals("device_name has the unescaped quotes", "say \"hi\"", stored!!.name)
    }

    @Test
    fun `rename 400 on a repeated name member and on text after the object`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val auth = bearer(session.secret.reveal())
        for (bodyText in listOf("""{"name":"a","name":"b"}""", """{"name":"a"}x""", """{"name":"a"} {""")) {
            val (status, resp) = renameRaw(session.tokenId, bodyText, auth)
            assertEquals("status for $bodyText", HttpStatusCode.BadRequest, status)
            assertEquals("body for $bodyText", BAD_NAME_BODY, resp)
        }
        val stored = runBlocking { tokenStore.deviceSessions(accountId) }.find { it.id == session.tokenId }
        assertNull("no name was stored by a refused body", stored!!.name)
    }

    @Test
    fun `rename 401 on no token bad scheme unknown token revoked token`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val live = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val revoked = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        runBlocking { tokenStore.revokeSession(revoked.tokenId) }
        val cases: List<String?> = listOf(
            null,
            "Basic " + live.secret.reveal(),
            "Bearer " + SyncRouteTestSupport.UNKNOWN_TOKEN,
            bearer(revoked.secret.reveal())
        )
        for (auth in cases) {
            val authString = auth ?: ""
            val (status, body) = rename(live.tokenId, "x", authString)
            assertEquals("auth $authString status", HttpStatusCode.Unauthorized, status)
            assertEquals("auth $authString body", SyncRouteTestSupport.UNAUTHORIZED_BODY, body)
        }
    }

    @Test
    fun `rename 403 on agent token`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val live = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val agent = bearer(SyncRouteTestSupport.agentToken(tokenStore, accountId))
        val (status, body) = rename(live.tokenId, "x", agent)
        assertEquals("status", HttpStatusCode.Forbidden, status)
        assertEquals("body", SyncRouteTestSupport.FORBIDDEN_BODY, body)
    }

    @Test
    fun `rename 503 on store failure`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        temp.db.close()
        val (status, body) = rename(session.tokenId, "x", bearer(session.secret.reveal()))
        assertEquals("status", HttpStatusCode.ServiceUnavailable, status)
        assertEquals("body", SyncRouteTestSupport.UNAVAILABLE_BODY, body)
    }

    @Test
    fun `rename never echoes any part of the id or name in any error`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val secret = session.secret.reveal()
        val bad = rename(session.tokenId + 1, "x", bearer(secret))
        assertFalse("404 does not contain id", bad.second.contains("${session.tokenId + 1}"))
        val (_, body400) = renameRaw(session.tokenId, "{\"name\":\"secret\"}", bearer(secret))
        assertFalse("400 does not contain name", body400.contains("secret"))
    }

    @Test
    fun `a session lists its own live sessions and marks the current one`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val second = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val expected = "{\"devices\":[" + row(first.tokenId, true, seen) + "," +
            row(second.tokenId, false, seen) + "]}"
        expectBody(expected, bearer(first.secret.reveal()))
    }
    @Test
    fun `a revoked session is not listed`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val second = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        assertTrue("the revoke must land", runBlocking { tokenStore.revokeSession(second.tokenId) })
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        expectBody("{\"devices\":[" + row(first.tokenId, true, seen) + "]}", bearer(first.secret.reveal()))
    }
    @Test
    fun `an expired session is not listed`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val second = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        TokenFixtures.expireSession(temp, second.tokenId)
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        expectBody("{\"devices\":[" + row(first.tokenId, true, seen) + "]}", bearer(first.secret.reveal()))
    }
    @Test
    fun `a session past the 180 day cap is not listed`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val created = TokenFixtures.START.toEpochMilli()
        val tooLate = created + Duration.ofDays(180).toMillis() + 1
        insertRow(accountId, created, tooLate)
        val seen = formatInstantMs(created)
        expectBody("{\"devices\":[" + row(first.tokenId, true, seen) + "]}", bearer(first.secret.reveal()))
    }
    @Test
    fun `another account's sessions are never listed`() {
        val alice = account()
        val bob = TokenFixtures.register(temp, "bob", 2).accountId
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, alice)
        SyncRouteTestSupport.issuedSession(tokenStore, bob)
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        expectBody("{\"devices\":[" + row(first.tokenId, true, seen) + "]}", bearer(first.secret.reveal()))
    }
    @Test
    fun `an agent token gets 403 and a dead token gets 401`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val live = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val dead = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        assertTrue("the revoke must land", runBlocking { tokenStore.revokeSession(dead.tokenId) })
        val revoked = bearer(dead.secret.reveal())
        val agent = bearer(SyncRouteTestSupport.agentToken(tokenStore, accountId))
        val unauthorized = SyncRouteTestSupport.UNAUTHORIZED_BODY
        val forbidden = SyncRouteTestSupport.FORBIDDEN_BODY
        val basic = "Basic " + live.secret.reveal()
        val unknown = "Bearer " + SyncRouteTestSupport.UNKNOWN_TOKEN
        val cases = listOf(
            Triple(null, HttpStatusCode.Unauthorized, unauthorized),
            Triple(basic, HttpStatusCode.Unauthorized, unauthorized),
            Triple(unknown, HttpStatusCode.Unauthorized, unauthorized),
            Triple(revoked, HttpStatusCode.Unauthorized, unauthorized),
            Triple(agent, HttpStatusCode.Forbidden, forbidden),
        )
        for ((authorization, expectedStatus, expectedBody) in cases) {
            val (status, body) = devices(authorization)
            assertEquals("status", expectedStatus, status)
            assertEquals("body", expectedBody, body)
        }
        val stillLive = runBlocking { tokenStore.resolve(live.secret.reveal()) } != null
        assertTrue("a refused call must not kill the live token", stillLive)
    }
    @Test
    fun `last seen is the expiry minus 30 days and never before the creation`() {
        val alice = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, alice)
        clock.set(TokenFixtures.START.plus(Duration.ofDays(10)))
        runBlocking { tokenStore.resolve(first.secret.reveal()) }
        val seen = formatInstantMs(clock.current.toEpochMilli())
        expectBody("{\"devices\":[" + row(first.tokenId, true, seen) + "]}", bearer(first.secret.reveal()))
        val bob = TokenFixtures.register(temp, "bob", 2).accountId
        clock.set(TokenFixtures.START.plus(Duration.ofDays(100)))
        val later = SyncRouteTestSupport.issuedSession(tokenStore, bob)
        clock.set(TokenFixtures.START)
        val created = formatInstantMs(TokenFixtures.START.plus(Duration.ofDays(100)).toEpochMilli())
        expectBody("{\"devices\":[" + row(later.tokenId, true, created, created) + "]}", bearer(later.secret.reveal()))
    }
    @Test
    fun `a session with no expiry reads its creation time`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val created = TokenFixtures.START.toEpochMilli() + Duration.ofDays(5).toMillis()
        val extraId = insertRow(accountId, created, null)
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val createdText = formatInstantMs(created)
        val tail = "{\"id\":$extraId,\"name\":null,\"last_seen\":\"$createdText\"," +
            "\"created_at\":\"$createdText\",\"current\":false}"
        val expected = "{\"devices\":[" + row(first.tokenId, true, seen) + "," +
            tail + "]}"
        expectBody(expected, bearer(first.secret.reveal()))
    }
    @Test
    fun `a password sign-in session lists a null name and a named one lists its name`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val plain = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val named = inTransaction(temp) { connection ->
            tokenStore.issueSessionOn(connection, accountId, "phone", clock.millis())
        }
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val namedRow = "{\"id\":${named.tokenId},\"name\":\"phone\",\"last_seen\":\"$seen\"," +
            "\"created_at\":\"$seen\",\"current\":false}"
        val expected = "{\"devices\":[" + row(plain.tokenId, true, seen) + "," +
            namedRow + "]}"
        expectBody(expected, bearer(plain.secret.reveal()))
    }
    @Test
    fun `a name with a quote a backslash and a newline is escaped`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val plain = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val weird = "a\"b\\c\n"
        val escaped = "\"a\\\"b\\\\c\\n\""
        val named = inTransaction(temp) { connection ->
            tokenStore.issueSessionOn(connection, accountId, weird, clock.millis())
        }
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val weirdRow = "{\"id\":${named.tokenId},\"name\":$escaped,\"last_seen\":\"$seen\"," +
            "\"created_at\":\"$seen\",\"current\":false}"
        val expected = "{\"devices\":[" + row(plain.tokenId, true, seen) + "," +
            weirdRow + "]}"
        expectBody(expected, bearer(plain.secret.reveal()))
    }
    @Test
    fun `the list is oldest first`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val oldest = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val middle = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val newest = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val expected = "{\"devices\":[" + row(oldest.tokenId, false, seen) + "," +
            row(middle.tokenId, true, seen) + "," +
            row(newest.tokenId, false, seen) + "]}"
        expectBody(expected, bearer(middle.secret.reveal()))
    }
    @Test
    fun `51 live sessions answer 50 rows and keep the newest`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val tokens = (1..51).map { SyncRouteTestSupport.issuedSession(tokenStore, accountId) }
        val current = tokens.last()
        val (status, body) = devices(bearer(current.secret.reveal()))
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("rows", 50, body.split("\"id\":").size - 1)
        assertFalse("the oldest session is dropped", body.contains("\"id\":${tokens.first().tokenId},"))
        assertTrue("the newest session is kept", body.contains("\"id\":${current.tokenId},"))
        assertEquals("one current row", 1, body.split("\"current\":true").size - 1)
    }
    @Test
    fun `no secret appears in any field`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val second = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val (status, body) = devices(bearer(first.secret.reveal()))
        assertEquals("status", HttpStatusCode.OK, status)
        assertFalse("the calling secret is absent", body.contains(first.secret.reveal()))
        assertFalse("the other secret is absent", body.contains(second.secret.reveal()))
    }
    @Test
    fun `the row has exactly five members and the answer exactly one`() {
        // The five members are id, name, last_seen, created_at and current, in that order.
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        expectBody("{\"devices\":[" + row(first.tokenId, true, seen) + "]}", bearer(first.secret.reveal()))
    }
    @Test
    fun `a store failure answers the fixed 503`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        temp.db.close()
        val (status, body) = devices(bearer(first.secret.reveal()))
        assertEquals("status", HttpStatusCode.ServiceUnavailable, status)
        assertEquals("body", SyncRouteTestSupport.UNAVAILABLE_BODY, body)
    }
    @Test
    fun `a name of 64 emoji is listed whole`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val plain = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val oneChar = "x"
        val emoji = "\uD83D\uDE00".repeat(64)
        val named = inTransaction(temp) { connection ->
            tokenStore.issueSessionOn(connection, accountId, oneChar, clock.millis())
        }
        val emoticon = inTransaction(temp) { connection ->
            tokenStore.issueSessionOn(connection, accountId, emoji, clock.millis())
        }
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val middle = "{\"id\":${named.tokenId},\"name\":\"$oneChar\",\"last_seen\":\"$seen\"," +
            "\"created_at\":\"$seen\",\"current\":false}"
        val last = "{\"id\":${emoticon.tokenId},\"name\":\"$emoji\",\"last_seen\":\"$seen\"," +
            "\"created_at\":\"$seen\",\"current\":false}"
        val expected = "{\"devices\":[" + row(plain.tokenId, true, seen) + "," +
            middle + "," + last + "]}"
        expectBody(expected, bearer(plain.secret.reveal()))
    }
}
