package dev.breaker.server.syncapi.tokens

import dev.breaker.server.syncapi.SESSION_PURGE_INTERVAL
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.runSessionPurgeSweep
import dev.breaker.server.syncapi.tokens.TokenFixtures.issuedOf
import java.time.Duration
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The session purge sweep: one pass at boot, then every 24 hours. */
internal class SessionPurgeSweepTest : TempDatabaseTest() {

    private val clock = MutableClock(TokenFixtures.START)

    private class World(
        val temp: TempDatabase,
        val store: TokenStore,
        val accountId: Long,
    )

    private fun world(): World {
        val temp = openTemp()
        val store = TokenFixtures.tokenStore(temp, clock)
        val account = TokenFixtures.register(temp, "alice", 1)
        return World(temp, store, account.accountId)
    }

    private fun session(w: World): IssuedToken = issuedOf(runBlocking { w.store.issueSession(w.accountId) })

    private fun setExpiresAtMs(w: World, tokenId: Long, expiresAtMs: Long?) {
        runBlocking {
            w.temp.db.transaction { connection ->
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

    private fun setRevokedAtMs(w: World, tokenId: Long, revokedAtMs: Long?) {
        runBlocking {
            w.temp.db.transaction { connection ->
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

    private fun tokenExists(w: World, tokenId: Long): Boolean = runBlocking {
        w.temp.db.transaction { connection ->
            connection.prepareStatement("SELECT 1 FROM tokens WHERE id = ?").use { statement ->
                statement.setLong(1, tokenId)
                statement.executeQuery().use { rows -> rows.next() }
            }
        }
    }

    private val D: Long = 86_400_000L

    @Test
    fun `the session purge interval is twenty-four hours`() {
        assertEquals("SESSION_PURGE_INTERVAL must be 24 hours", Duration.ofHours(24), SESSION_PURGE_INTERVAL)
    }

    @Test
    fun `the boot pass deletes a dead session before the first pause and the pause gets the interval`() {
        val w = world()
        val dead = session(w)
        val expiresAtMs = clock.millis() - 31 * D
        setExpiresAtMs(w, dead.tokenId, expiresAtMs)
        setRevokedAtMs(w, dead.tokenId, null)

        val paused = ArrayList<Duration>()
        runBlocking(SupervisorJob()) {
            val child = launch {
                runSessionPurgeSweep(
                    w.store,
                    pause = { duration ->
                        paused.add(duration)
                        throw CancellationException("test")
                    },
                )
            }
            try {
                child.join()
            } catch (_: CancellationException) {
                // expected: the loop ends
            }
        }

        assertFalse("the dead row is gone after the first sweep", tokenExists(w, dead.tokenId))
        assertEquals("the pause was called once", 1, paused.size)
        assertEquals("the interval passed to pause is 24 hours", Duration.ofHours(24), paused[0])
    }

    @Test
    fun `a pass runs again after every pause`() {
        val w = world()
        val paused = ArrayList<Duration>()
        var passCount = 0
        var deadId = 0L

        runBlocking(SupervisorJob()) {
            val child = launch {
                runSessionPurgeSweep(
                    w.store,
                    pause = { duration ->
                        passCount++
                        if (passCount == 1) {
                            // Insert a dead row during the first pause
                            val dead = session(w)
                            deadId = dead.tokenId
                            val expiresAtMs = clock.millis() - 31 * D
                            setExpiresAtMs(w, dead.tokenId, expiresAtMs)
                            setRevokedAtMs(w, dead.tokenId, null)
                        }
                        paused.add(duration)
                        if (passCount == 2) throw CancellationException("test")
                    },
                )
            }
            try {
                child.join()
            } catch (_: CancellationException) {
                // expected
            }
        }

        assertEquals("two pauses", 2, paused.size)
        assertTrue("a dead row was made during the first pause", deadId != 0L)
        assertFalse("the row made during the first pause was deleted by the second pass", tokenExists(w, deadId))
    }

    @Test
    fun `a failing pass over a closed database is swallowed and the loop goes on`() {
        val w = world()
        w.temp.closeKeepingFiles()

        val paused = ArrayList<Duration>()
        runBlocking(SupervisorJob()) {
            val child = launch {
                runSessionPurgeSweep(
                    w.store,
                    pause = { duration ->
                        paused.add(duration)
                        if (paused.size == 2) throw CancellationException("test")
                    },
                )
            }
            try {
                child.join()
            } catch (_: CancellationException) {
                // expected
            }
        }

        assertEquals("the loop called pause after swallowing the failure", 2, paused.size)
    }

    @Test
    fun `a cancellation raised by a pass ends the loop`() {
        val w = world()
        val paused = ArrayList<Duration>()

        runBlocking(SupervisorJob()) {
            val child = launch {
                runSessionPurgeSweep(
                    w.store,
                    pause = { duration ->
                        paused.add(duration)
                        if (paused.size == 1) coroutineContext[Job]!!.cancel()
                    },
                )
            }
            try {
                child.join()
            } catch (_: CancellationException) {
                // expected
            }
        }

        assertEquals("one pause only (cancellation ends the loop)", 1, paused.size)
    }

    @Test
    fun `a live session is not deleted by a pass`() {
        val w = world()
        val live = session(w)
        setExpiresAtMs(w, live.tokenId, clock.millis() + 1 * D)
        setRevokedAtMs(w, live.tokenId, null)

        try {
            runBlocking {
                runSessionPurgeSweep(w.store, pause = { throw CancellationException("test") })
            }
        } catch (_: CancellationException) {
            // expected: the pause ends the loop after the first pass
        }

        assertTrue("the live session stays after the pass", tokenExists(w, live.tokenId))
    }

    @Test
    fun `a failed pass is logged with the class name only`() {
        val w = world()
        w.temp.closeKeepingFiles()

        val loggerName = "dev.breaker.server.syncapi.sessionpurge"
        val records = ArrayList<LogRecord>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records.add(record)
            }
            override fun flush() {}
            override fun close() {}
            override fun isLoggable(record: LogRecord): Boolean = true
        }
        val logger = Logger.getLogger(loggerName)
        val oldLevel = logger.level
        logger.level = Level.ALL
        logger.addHandler(handler)
        try {
            runBlocking(SupervisorJob()) {
                val child = launch {
                    runSessionPurgeSweep(w.store, pause = { throw CancellationException("test") })
                }
                try {
                    child.join()
                } catch (_: CancellationException) {
                    // expected
                }
            }
        } finally {
            logger.removeHandler(handler)
            logger.level = oldLevel
        }

        val warns = records.filter { it.level == Level.WARNING }
        assertEquals("exactly one WARN record for the failing sweep", 1, warns.size)
        val message = warns[0].message
        assertTrue("log must carry the exception class name, was: $message", message.contains("IllegalStateException"))
        assertFalse("log must not carry the exception message (path/key), was: $message", message.contains("the database is closed"))
    }
}
