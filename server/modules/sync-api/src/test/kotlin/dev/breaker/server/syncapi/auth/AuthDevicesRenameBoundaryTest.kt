package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The 64 code point limit of the rename name is checked before the name is trimmed. A name of 64 code
 * points with a space at either end is refused and renames nothing. A name of exactly 64 code points is
 * stored, and so is one built from a character outside the basic plane.
 */
internal class AuthDevicesRenameBoundaryTest : TempDatabaseTest() {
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

    private fun storedName(accountId: Long, tokenId: Long): String? {
        val row = runBlocking { tokenStore.deviceSessions(accountId) }.find { it.id == tokenId }
        return checkNotNull(row) { "the session row is missing from the device list" }.name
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

    @Test
    fun `rename 400 on 64 code points with a trailing space and renames nothing`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val name = "a".repeat(64) + " "
        val (status, body) = rename(session.tokenId, name, bearer(session.secret.reveal()))
        assertEquals("status: 65 code points before trimming must be refused with 400", HttpStatusCode.BadRequest, status)
        assertEquals("body: a refused rename must answer the one refused-name body", BAD_NAME_BODY, body)
        assertNull("stored name: a refused rename must leave the name unchanged", storedName(accountId, session.tokenId))
    }

    @Test
    fun `rename 400 on 64 code points with a leading space and renames nothing`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val name = " " + "a".repeat(64)
        val (status, body) = rename(session.tokenId, name, bearer(session.secret.reveal()))
        assertEquals("status: 65 code points before trimming must be refused with 400", HttpStatusCode.BadRequest, status)
        assertEquals("body: a refused rename must answer the one refused-name body", BAD_NAME_BODY, body)
        assertNull("stored name: a refused rename must leave the name unchanged", storedName(accountId, session.tokenId))
    }

    @Test
    fun `rename 204 on exactly 64 code points and stores the name`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val name = "a".repeat(64)
        val (status, _) = rename(session.tokenId, name, bearer(session.secret.reveal()))
        assertEquals("status: exactly 64 code points must be accepted with 204", HttpStatusCode.NoContent, status)
        assertEquals("stored name: the 64 code point name must be stored", name, storedName(accountId, session.tokenId))
    }

    @Test
    fun `rename 204 on 64 code points outside the basic plane`() {
        val accountId = account()
        clock.set(TokenFixtures.START)
        val session = SyncRouteTestSupport.issuedSession(tokenStore, accountId)
        val name = String(Character.toChars(0x1F69A)).repeat(64)
        val (status, _) = rename(session.tokenId, name, bearer(session.secret.reveal()))
        assertEquals("status: 64 code points outside the basic plane must be accepted with 204", HttpStatusCode.NoContent, status)
        assertEquals("stored name: the 64 code point name must be stored", name, storedName(accountId, session.tokenId))
    }
}
