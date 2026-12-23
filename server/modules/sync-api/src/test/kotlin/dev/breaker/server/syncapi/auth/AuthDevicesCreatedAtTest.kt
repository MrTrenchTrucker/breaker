package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import dev.breaker.server.syncapi.transcriptions.formatInstantMs
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.time.Duration

// The created_at member of each device row: the creation time of the session's token row, in the
// same text form as last_seen. These tests read the token row's creation time from the table.
internal class AuthDevicesCreatedAtTest : TempDatabaseTest() {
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

    private fun storedCreatedAt(tokenId: Long): Long = inTransaction(temp) { connection ->
        connection.prepareStatement("SELECT created_at_ms FROM tokens WHERE id = ?").use { statement ->
            statement.setLong(1, tokenId)
            statement.executeQuery().use { rows ->
                check(rows.next()) { "sync-api test: token row missing" }
                rows.getLong(1)
            }
        }
    }

    private fun insertRow(accountId: Long, createdMs: Long, expiresMs: Long?): Long = inTransaction(temp) { connection ->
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

    private fun deviceRow(id: Long, name: String?, seen: String, created: String, current: Boolean): String {
        val nameText = if (name == null) "null" else "\"$name\""
        return "{\"id\":$id,\"name\":$nameText,\"last_seen\":\"$seen\",\"created_at\":\"$created\",\"current\":$current}"
    }

    private fun expectBody(expected: String, authorization: String) {
        val (status, body) = listDevices(authorization)
        assertEquals("status", HttpStatusCode.OK, status)
        assertEquals("body", expected, body)
    }

    private fun listDevices(authorization: String): Pair<HttpStatusCode, String> = runBlocking {
        var status = HttpStatusCode.OK
        var text = ""
        testApplication {
            application { authDevicesRoute(tokenStore) }
            val response = client.get("/v1/auth/devices") {
                header(HttpHeaders.Authorization, authorization)
            }
            status = response.status
            text = response.bodyAsText()
        }
        Pair(status, text)
    }

    @Test
    fun `created at is the creation time when a use moved the expiry`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val usedAt = TokenFixtures.START.plus(Duration.ofDays(10))
        clock.set(usedAt)
        runBlocking { tokenStore.resolve(session.secret.reveal()) }
        val created = storedCreatedAt(session.tokenId)
        assertEquals("fixture: the token row creation time", TokenFixtures.START.toEpochMilli(), created)
        val seen = formatInstantMs(usedAt.toEpochMilli())
        val createdText = formatInstantMs(created)
        assertFalse("the two texts must differ for this case", seen == createdText)
        expectBody(
            "{\"devices\":[" + deviceRow(session.tokenId, null, seen, createdText, true) + "]}",
            bearer(session.secret.reveal()),
        )
    }

    @Test
    fun `a row with no expiry shows its creation time in both fields`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val created = TokenFixtures.START.toEpochMilli() + Duration.ofDays(5).toMillis()
        val extraId = insertRow(accountId, created, null)
        val createdText = formatInstantMs(created)
        val startText = formatInstantMs(TokenFixtures.START.toEpochMilli())
        expectBody(
            "{\"devices\":[" + deviceRow(session.tokenId, null, startText, startText, true) + "," +
                deviceRow(extraId, null, createdText, createdText, false) + "]}",
            bearer(session.secret.reveal()),
        )
    }

    @Test
    fun `the row members come in the order id name last_seen created_at current`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val plain = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val named = inTransaction(temp) { connection ->
            tokenStore.issueSessionOn(connection, accountId, "phone", clock.millis())
        }
        val seen = formatInstantMs(TokenFixtures.START.toEpochMilli())
        val expected = "{\"devices\":[" +
            "{\"id\":${plain.tokenId},\"name\":null,\"last_seen\":\"$seen\",\"created_at\":\"$seen\",\"current\":true}," +
            "{\"id\":${named.tokenId},\"name\":\"phone\",\"last_seen\":\"$seen\",\"created_at\":\"$seen\",\"current\":false}" +
            "]}"
        expectBody(expected, bearer(plain.secret.reveal()))
    }

    @Test
    fun `two sessions made at different times each carry their own creation time`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val first = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val laterAt = TokenFixtures.START.plus(Duration.ofDays(3))
        clock.set(laterAt)
        val second = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val firstCreated = storedCreatedAt(first.tokenId)
        val secondCreated = storedCreatedAt(second.tokenId)
        assertEquals("fixture: first creation time", TokenFixtures.START.toEpochMilli(), firstCreated)
        assertEquals("fixture: second creation time", laterAt.toEpochMilli(), secondCreated)
        // Each session is used at a later time, so each last-seen text differs from its creation text.
        val firstUsedAt = TokenFixtures.START.plus(Duration.ofDays(10))
        clock.set(firstUsedAt)
        runBlocking { tokenStore.resolve(first.secret.reveal()) }
        val secondUsedAt = TokenFixtures.START.plus(Duration.ofDays(20))
        clock.set(secondUsedAt)
        runBlocking { tokenStore.resolve(second.secret.reveal()) }
        val firstSeen = formatInstantMs(firstUsedAt.toEpochMilli())
        val secondSeen = formatInstantMs(secondUsedAt.toEpochMilli())
        assertFalse("the first row's two texts must differ", firstSeen == formatInstantMs(firstCreated))
        assertFalse("the second row's two texts must differ", secondSeen == formatInstantMs(secondCreated))
        // The list is read at the second session's last use, with its own bearer.
        val expected = "{\"devices\":[" +
            deviceRow(first.tokenId, null, firstSeen, formatInstantMs(firstCreated), false) + "," +
            deviceRow(second.tokenId, null, secondSeen, formatInstantMs(secondCreated), true) + "]}"
        expectBody(expected, bearer(second.secret.reveal()))
    }
}
