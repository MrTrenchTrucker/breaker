package dev.breaker.server.syncapi.tokens

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.TokenFixtures.issuedOf
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The session purge: one pass deletes dead rows, live rows are never touched. */
internal class TokenStoreSessionPurgeTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var clock: MutableClock
    private lateinit var store: TokenStore
    private var userId: Long = 0L

    @Before
    fun openStore() {
        temp = openTemp()
        clock = MutableClock(TokenFixtures.START)
        store = TokenFixtures.tokenStore(temp, clock)
        userId = TokenFixtures.register(temp, "member", 2).accountId
    }

    private fun session(): IssuedToken = issuedOf(runBlocking { store.issueSession(userId) })

    private fun agent(expiresAt: Instant?): IssuedToken =
        issuedOf(runBlocking { store.issueAgent(userId, AgentScope.TRANSCRIBE, "bot", expiresAt) })

    private fun advanceDays(days: Long) = clock.advance(Duration.ofDays(days))

    private fun setRevokedAtMs(tokenId: Long, revokedAtMs: Long?) {
        runBlocking {
            temp.db.transaction { connection ->
                val sql = if (revokedAtMs == null)
                    "UPDATE tokens SET revoked_at_ms = NULL WHERE id = ?"
                else
                    "UPDATE tokens SET revoked_at_ms = ? WHERE id = ?"
                connection.prepareStatement(sql).use { statement ->
                    if (revokedAtMs != null) statement.setLong(1, revokedAtMs)
                    statement.setLong(if (revokedAtMs == null) 1 else 2, tokenId)
                    statement.executeUpdate()
                }
            }
        }
    }

    private fun setExpiresAtMs(tokenId: Long, expiresAtMs: Long?) {
        runBlocking {
            temp.db.transaction { connection ->
                val sql = if (expiresAtMs == null)
                    "UPDATE tokens SET expires_at_ms = NULL WHERE id = ?"
                else
                    "UPDATE tokens SET expires_at_ms = ? WHERE id = ?"
                connection.prepareStatement(sql).use { statement ->
                    if (expiresAtMs != null) statement.setLong(1, expiresAtMs)
                    statement.setLong(if (expiresAtMs == null) 1 else 2, tokenId)
                    statement.executeUpdate()
                }
            }
        }
    }

    private fun setCreatedAtMs(tokenId: Long, createdAtMs: Long) {
        runBlocking {
            temp.db.transaction { connection ->
                connection.prepareStatement("UPDATE tokens SET created_at_ms = ? WHERE id = ?").use { statement ->
                    statement.setLong(1, createdAtMs)
                    statement.setLong(2, tokenId)
                    statement.executeUpdate()
                }
            }
        }
    }

    private fun tokenExists(tokenId: Long): Boolean = runBlocking {
        temp.db.transaction { connection ->
            connection.prepareStatement("SELECT 1 FROM tokens WHERE id = ?").use { statement ->
                statement.setLong(1, tokenId)
                statement.executeQuery().use { rows -> rows.next() }
            }
        }
    }

    private fun resolve(text: String): ResolvedToken? = runBlocking { store.resolve(text) }

    private val D: Long = 86_400_000L // one day in milliseconds

    @Test
    fun `a session expired exactly thirty days ago is deleted`() {
        val issued = session()
        val expiresAtMs = clock.millis() - 30 * D
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns count of deleted rows", 1, deleted)
        assertNull("the expired session is gone", resolve(issued.secret.reveal()))
        assertEquals("the row no longer exists", false, tokenExists(issued.tokenId))
    }

    @Test
    fun `a session expired thirty days less one millisecond ago is kept`() {
        val issued = session()
        val expiresAtMs = clock.millis() - 30 * D + 1
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertTrue("the row is kept", tokenExists(issued.tokenId))
        assertEquals("the row still exists", true, tokenExists(issued.tokenId))
    }

    @Test
    fun `a session expired twenty-nine days and twenty-three hours ago is kept`() {
        val issued = session()
        val expiresAtMs = clock.millis() - 29 * D - 23 * 3_600_000L
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertTrue("the row is kept", tokenExists(issued.tokenId))
    }

    @Test
    fun `a session revoked thirty-one days ago is deleted when its expiry is still ahead`() {
        val issued = session()
        val revokedAtMs = clock.millis() - 31 * D
        val expiresAtMs = clock.millis() + 10 * D
        setRevokedAtMs(issued.tokenId, revokedAtMs)
        setExpiresAtMs(issued.tokenId, expiresAtMs)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns count of deleted rows", 1, deleted)
        assertNull("the revoked session is gone", resolve(issued.secret.reveal()))
    }

    @Test
    fun `a session revoked twenty-nine days ago is kept`() {
        val issued = session()
        val revokedAtMs = clock.millis() - 29 * D
        val expiresAtMs = clock.millis() + 1 * D
        setRevokedAtMs(issued.tokenId, revokedAtMs)
        setExpiresAtMs(issued.tokenId, expiresAtMs)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertTrue("the row is kept", tokenExists(issued.tokenId))
    }

    @Test
    fun `a session expired thirty-one days ago and revoked yesterday is deleted`() {
        val issued = session()
        val expiresAtMs = clock.millis() - 31 * D
        val revokedAtMs = clock.millis() - 1 * D
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, revokedAtMs)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns count of deleted rows", 1, deleted)
        assertNull("the session is gone (earlier end counts)", resolve(issued.secret.reveal()))
    }

    @Test
    fun `a live session with a future expiry and no revoke is kept`() {
        val issued = session()
        val expiresAtMs = clock.millis() + 1 * D
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertNotNull("the session is still live", resolve(issued.secret.reveal()))
    }

    @Test
    fun `a session with no expiry and no revoke is kept`() {
        val issued = session()
        setExpiresAtMs(issued.tokenId, null)
        setRevokedAtMs(issued.tokenId, null)
        setCreatedAtMs(issued.tokenId, clock.millis() - 400 * D)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertNotNull("the session is still live (live rule of SESSION_LIVE_SQL)", resolve(issued.secret.reveal()))
    }

    @Test
    fun `a session with no expiry that was revoked thirty-one days ago is deleted`() {
        val issued = session()
        setExpiresAtMs(issued.tokenId, null)
        val revokedAtMs = clock.millis() - 31 * D
        setRevokedAtMs(issued.tokenId, revokedAtMs)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns count of deleted rows", 1, deleted)
        assertNull("the revoked session is gone", resolve(issued.secret.reveal()))
    }

    @Test
    fun `an agent token revoked thirty-one days ago is kept`() {
        val issued = agent(null)
        val revokedAtMs = clock.millis() - 31 * D
        setRevokedAtMs(issued.tokenId, revokedAtMs)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero (agent tokens never purged)", 0, deleted)
        assertEquals("the agent token row still exists", true, tokenExists(issued.tokenId))
    }

    @Test
    fun `an agent token that expired thirty-one days ago is kept`() {
        val issued = agent(TokenFixtures.START.plus(Duration.ofDays(1)))
        val expiresAtMs = clock.millis() - 31 * D
        setExpiresAtMs(issued.tokenId, expiresAtMs)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero (agent tokens never purged)", 0, deleted)
        assertEquals("the agent token row still exists", true, tokenExists(issued.tokenId))
    }

    @Test
    fun `a session past its 180-day cap whose cap instant is thirty days back is deleted`() {
        val issued = session()
        val createdAtMs = clock.millis() - 210 * D
        val expiresAtMs = createdAtMs + 181 * D // past the 180-day cap
        setCreatedAtMs(issued.tokenId, createdAtMs)
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)
        // cap instant = createdAtMs + 180D = clock.millis() - 30D = cutoff

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns count of deleted rows", 1, deleted)
        assertNull("the session past its cap is gone", resolve(issued.secret.reveal()))
    }

    @Test
    fun `a session past its 180-day cap whose cap instant is twenty-nine days back is kept`() {
        val issued = session()
        val createdAtMs = clock.millis() - 209 * D
        val expiresAtMs = createdAtMs + 181 * D // past the 180-day cap
        setCreatedAtMs(issued.tokenId, createdAtMs)
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)
        // cap instant = createdAtMs + 180D = clock.millis() - 29D > cutoff

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertTrue("the row is kept", tokenExists(issued.tokenId))
    }

    @Test
    fun `a purge deletes the dead rows of every account and keeps each account's live rows`() {
        val bobId = TokenFixtures.register(temp, "bob", 3).accountId
        val bobStore = TokenFixtures.tokenStore(temp, clock)
        val aliceDead = session()
        val aliceLive = session()
        val bobDead = issuedOf(runBlocking { bobStore.issueSession(bobId) })

        val expiresAtMs = clock.millis() - 31 * D
        setExpiresAtMs(aliceDead.tokenId, expiresAtMs)
        setRevokedAtMs(aliceDead.tokenId, null)
        setExpiresAtMs(aliceLive.tokenId, clock.millis() + 1 * D)
        setRevokedAtMs(aliceLive.tokenId, null)
        setExpiresAtMs(bobDead.tokenId, expiresAtMs)
        setRevokedAtMs(bobDead.tokenId, null)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("two dead rows deleted (aliceDead, bobDead)", 2, deleted)
        assertNull("aliceDead is gone", resolve(aliceDead.secret.reveal()))
        assertNotNull("aliceLive stays", resolve(aliceLive.secret.reveal()))
        assertNull("bobDead is gone", resolve(bobDead.secret.reveal()))
    }

    @Test
    fun `a purge with nothing dead returns zero and changes no row`() {
        val alive = session()
        setExpiresAtMs(alive.tokenId, clock.millis() + 1 * D)
        setRevokedAtMs(alive.tokenId, null)

        val deleted = runBlocking { store.purgeDeadSessions() }

        assertEquals("purge returns zero", 0, deleted)
        assertNotNull("the live session stays", resolve(alive.secret.reveal()))
        // Total row count unchanged
        val count = runBlocking { TokenFixtures.tokenRowCount(temp) }
        assertEquals("total token row count unchanged", 1L, count)
    }

    @Test
    fun `a purge leaves the pull floor unchanged`() {
        val live = session()
        val dead = session()
        val expiresAtMs = clock.millis() - 31 * D
        setExpiresAtMs(dead.tokenId, expiresAtMs)
        setRevokedAtMs(dead.tokenId, null)
        setExpiresAtMs(live.tokenId, clock.millis() + 1 * D)
        setRevokedAtMs(live.tokenId, null)

        // Set a pulled change number on the live session
        val since = 42L
        runBlocking {
            temp.db.transaction { connection ->
                store.setPulledChangeOn(connection, live.tokenId, userId, since)
            }
        }

        val floorBefore = runBlocking { temp.db.transaction { connection -> store.pullFloorOn(connection, userId) } }
        runBlocking { store.purgeDeadSessions() }
        val floorAfter = runBlocking { temp.db.transaction { connection -> store.pullFloorOn(connection, userId) } }

        assertEquals("pull floor unchanged after purge", floorBefore, floorAfter)
    }

    @Test
    fun `a purge leaves the device list unchanged`() {
        val live = session()
        val dead = session()
        val expiresAtMs = clock.millis() - 31 * D
        setExpiresAtMs(dead.tokenId, expiresAtMs)
        setRevokedAtMs(dead.tokenId, null)
        setExpiresAtMs(live.tokenId, clock.millis() + 1 * D)
        setRevokedAtMs(live.tokenId, null)

        val devicesBefore = runBlocking { store.deviceSessions(userId) }
        runBlocking { store.purgeDeadSessions() }
        val devicesAfter = runBlocking { store.deviceSessions(userId) }

        assertEquals("device list unchanged after purge", devicesBefore, devicesAfter)
    }

    @Test
    fun `a purged session cannot resolve and its id is not reused`() {
        val issued = session()
        val expiresAtMs = clock.millis() - 31 * D
        setExpiresAtMs(issued.tokenId, expiresAtMs)
        setRevokedAtMs(issued.tokenId, null)

        runBlocking { store.purgeDeadSessions() }

        assertNull("purged session cannot resolve", resolve(issued.secret.reveal()))
        assertEquals("purged row is gone", false, tokenExists(issued.tokenId))

        // Issue a new session - its id must be larger (AUTOINCREMENT)
        val newSession = session()
        assertEquals("new session gets a larger id (id not reused)", true, newSession.tokenId > issued.tokenId)
    }
}
