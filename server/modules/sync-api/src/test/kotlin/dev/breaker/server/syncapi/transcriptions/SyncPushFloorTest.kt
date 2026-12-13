package dev.breaker.server.syncapi.transcriptions

import dev.breaker.server.syncapi.accounts.Role
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.CLIENT_ID
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.pushBody
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

// #104: the server push floor. At key_version 1 and above the sealed body must be canonical base64
// that decodes to at least RecordFrame.MIN_FRAME_BYTES (28) bytes; shorter or non-canonical is
// refused with the same answer the shape check gives. key_version 0 keeps the plaintext-era rule.
internal class SyncPushFloorTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var clock: MutableClock
    private lateinit var tokenStore: TokenStore
    private lateinit var store: TranscriptionStore
    private var accountId: Long = 0L
    private var token: String = ""

    // 27 decoded bytes: one short of the floor.
    private val FRAME_27 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBka"
    // 28 decoded bytes: exactly the floor, canonical.
    private val FRAME_28 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGw=="
    // 40 characters and 28 decoded bytes, but the last character carries stray bits: non-canonical.
    private val FRAME_NONCANON = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGv=="
    // 5 decoded bytes ("hello"): the plaintext-era short body.
    private val SHORT = "aGVsbG8="

    @Before
    fun setUp() {
        temp = openTemp()
        clock = MutableClock(TokenFixtures.START)
        tokenStore = TokenFixtures.tokenStore(temp, clock)
        store = SyncRouteTestSupport.newStore(temp, clock)
        val owner = TokenFixtures.register(temp, "alice", 1)
        assertEquals("sync-api: the first account must be the admin", Role.ADMIN, owner.role)
        accountId = owner.accountId
        token = SyncRouteTestSupport.sessionToken(tokenStore, accountId)
    }

    private fun push(body: String): SyncReply = SyncRouteTestSupport.postSync(tokenStore, store, token, body)

    private fun storedCount(): Int = runBlocking { store.list(accountId) }.size

    // The fixed 400 answer a refused body gives: the same status and message the shape check uses.
    private val REFUSAL_BODY = """{"error":"bad_request","message":"$MESSAGE_ENCRYPTED"}"""

    @Test
    fun `a key_version 1 body of 27 decoded bytes is refused with the shape answer`() {
        val reply = push(pushBody(CLIENT_ID, "1", FRAME_27))
        assertEquals("sync-api: 27-byte body status", HttpStatusCode.BadRequest, reply.status)
        assertEquals("sync-api: 27-byte body answer", REFUSAL_BODY, reply.body)
        assertEquals("sync-api: a refused 27-byte body stores nothing", 0, storedCount())
    }

    @Test
    fun `a key_version 1 body of 28 decoded bytes is accepted`() {
        TranscriptionFixtures.setKeyVersion(temp, accountId, 1)
        val reply = push(pushBody(CLIENT_ID, "1", FRAME_28))
        assertEquals("sync-api: 28-byte body status", HttpStatusCode.NoContent, reply.status)
        assertEquals("sync-api: the 28-byte body stores one row", 1, storedCount())
    }

    @Test
    fun `a key_version 1 body of 5 decoded bytes is refused with the shape answer`() {
        val reply = push(pushBody(CLIENT_ID, "1", SHORT))
        assertEquals("sync-api: 5-byte body status", HttpStatusCode.BadRequest, reply.status)
        assertEquals("sync-api: 5-byte body answer", REFUSAL_BODY, reply.body)
        assertEquals("sync-api: a refused 5-byte body stores nothing", 0, storedCount())
    }

    @Test
    fun `a key_version 1 body with non-zero trailing bits is refused with the shape answer`() {
        val reply = push(pushBody(CLIENT_ID, "1", FRAME_NONCANON))
        assertEquals("sync-api: non-canonical body status", HttpStatusCode.BadRequest, reply.status)
        assertEquals("sync-api: non-canonical body answer", REFUSAL_BODY, reply.body)
        assertEquals("sync-api: a refused non-canonical body stores nothing", 0, storedCount())
    }

    @Test
    fun `a key_version 0 short body is still accepted`() {
        val reply = push(pushBody(CLIENT_ID, "0", SHORT))
        assertEquals("sync-api: key_version 0 short body status", HttpStatusCode.NoContent, reply.status)
        assertEquals("sync-api: the key_version 0 short body stores one row", 1, storedCount())
    }

    @Test
    fun `the floor refusal is the same answer the shape refusal gives`() {
        // A shape refusal (empty encrypted at key_version 0) and a floor refusal (27 bytes at
        // key_version 1) must answer with the same status and the same message.
        val shape = push(pushBody(CLIENT_ID, "0", ""))
        val floor = push(pushBody(CLIENT_ID, "1", FRAME_27))
        assertEquals("sync-api: shape and floor refusal status match", shape.status, floor.status)
        assertEquals("sync-api: shape and floor refusal body match", shape.body, floor.body)
        assertEquals("sync-api: the refusal is the fixed 400", HttpStatusCode.BadRequest, floor.status)
        assertEquals("sync-api: the refusal carries the encrypted message", REFUSAL_BODY, floor.body)
    }
}