package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.RateLimitResult
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.settings.ServerSettingsStore
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import dev.breaker.server.syncapi.transcriptions.syncRoutes
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val WAIT_SECONDS = 20L

/**
 * The counter clock is read after the session check and before the counter is written: a request stands there
 * until the test lets it go.
 */
private class HeldClock : Clock() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId?): Clock = this

    override fun instant(): Instant {
        entered.countDown()
        check(release.await(WAIT_SECONDS, TimeUnit.SECONDS)) { "sync-api test: the held request was not let go" }
        return TokenFixtures.START
    }
}

/** A request that was under way when its account was deleted, and a counter row that turns up late. */
internal class AccountCounterAfterDeleteTest : TempDatabaseTest() {

    // Not sqlite_sequence: it holds the last number that was given out, which is no data of an account.
    private fun mentions(rows: Map<String, List<List<Any?>>>, id: Long): List<String> = (rows - "sqlite_sequence").flatMap { (table, list) ->
        list.filter { row -> row.any { cell -> cell == id || (cell is String && cell.contains("$id")) } }
            .map { "$table $it" }
    }

    /** Holds [request] of the target after its session check, deletes the account, lets it go; its status. */
    private fun heldOverTheDelete(
        request: suspend ApplicationTestBuilder.(token: String) -> HttpResponse,
    ): Int {
        val rig = DeleteRig(openTemp())
        val (rootId, targetId) = rig.seed()
        val admin = rig.session(rootId)
        val target = rig.session(targetId)
        val clock = HeldClock()
        val counters = RateLimitCounterStore(rig.temp.db, clock)
        val store = SyncRouteTestSupport.newStore(rig.temp)
        val settings = ServerSettingsStore(rig.temp.db)
        var status: Int? = null
        val held = thread(isDaemon = true) {
            runBlocking {
                testApplication {
                    application { syncRoutes(rig.tokens, store, counters, settings) }
                    status = request(target).status.value
                }
            }
        }
        try {
            assertTrue("the request reached the counter", clock.entered.await(WAIT_SECONDS, TimeUnit.SECONDS))
            val (code, body) = rig.post(admin, deleteBody(TARGET))
            assertEquals(body, 200, code)
        } finally {
            clock.release.countDown()
        }
        held.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS))
        assertFalse("the held request ended", held.isAlive)
        assertEquals(emptyList<String>(), mentions(rig.rows(), targetId))
        return checkNotNull(status)
    }

    @Test(timeout = 60_000)
    fun `a push under way over the delete leaves no counter row`() {
        val status = heldOverTheDelete { token ->
            client.post("/v1/sync") {
                header("Authorization", "Bearer $token")
                setBody(SyncRouteTestSupport.pushBody(SyncRouteTestSupport.CLIENT_ID, "0", SyncRouteTestSupport.ENCRYPTED))
                contentType(ContentType.Application.Json)
            }
        }
        assertNotEquals("the push is not limited", 429, status)
    }

    @Test(timeout = 60_000)
    fun `an older read under way over the delete leaves no counter row`() {
        val status = heldOverTheDelete { token ->
            client.get("/v1/transcriptions/older?older_than=${TokenFixtures.START.toEpochMilli()}") {
                header("Authorization", "Bearer $token")
            }
        }
        assertEquals(200, status)
    }

    @Test
    fun `a counter row that turns up before the delete is finished is gone after the answer`() {
        val rig = DeleteRig(openTemp())
        val (rootId, targetId) = rig.seed()
        var written = false
        rig.speech.answer = { id, gone ->
            if (gone) {
                rig.temp.db.transaction { connection ->
                    connection.createStatement().use {
                        it.execute(
                            "INSERT INTO rate_limit_counters (route, address, count, window_start_ms) " +
                                "VALUES ('sync', 'acct:$id', 1, 1)",
                        )
                    }
                }
                written = true
            }
            true
        }
        val (code, body) = rig.post(rig.session(rootId), deleteBody(TARGET))
        assertEquals(body, 200, code)
        assertTrue("the row was written between the two steps", written)
        assertEquals(emptyList<String>(), mentions(rig.rows(), targetId))
    }

    @Test
    fun `an account that is gone evicts no row of a full table`() {
        val temp = openTemp()
        val id = TokenFixtures.register(temp, "alice", 1).accountId
        val counters = RateLimitCounterStore(temp.db, Clock.fixed(TokenFixtures.START, ZoneOffset.UTC), maxRows = 1)
        fun addresses(): List<String> = inTransaction(temp) {
            TestDatabases.strings(it, "SELECT address FROM rate_limit_counters ORDER BY address")
        }
        runBlocking { counters.check("sync", "10.0.0.1", 5) }
        assertEquals(RateLimitResult.Allowed, runBlocking { counters.check("sync", "acct:${id + 1}", 5) })
        assertEquals(listOf("10.0.0.1"), addresses())
        runBlocking { counters.check("sync", "acct:$id", 5) }
        assertEquals("an account that exists is counted", listOf("acct:$id"), addresses())
    }
}
