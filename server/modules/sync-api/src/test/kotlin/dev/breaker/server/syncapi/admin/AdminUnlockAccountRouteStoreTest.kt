package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.auth.Reply
import dev.breaker.server.syncapi.auth.ResetRouteTestBase
import dev.breaker.server.syncapi.auth.runSql
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Tests for [adminUnlockAccountRoute] that need a store failure or the log: a failing lookup or clear
 * answers the fixed 503 and changes nothing, and one INFO line is written for each success only.
 */
internal class AdminUnlockAccountRouteStoreTest : ResetRouteTestBase() {

    private val unlockPath = "/v1/admin/unlock-account"
    private val loggerName = "dev.breaker.server.syncapi.adminunlock"
    private val addressA = "10.0.0.1"

    private fun postUnlock(bearer: String?, body: String): Reply {
        var reply: Reply? = null
        runBlocking {
            testApplication {
                application { adminUnlockAccountRoute(tokenStore, accountStore) }
                val response = client.post(unlockPath) {
                    if (bearer != null) header(HttpHeaders.Authorization, "Bearer $bearer")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                reply = Reply(response.status, response.bodyAsText())
            }
        }
        return checkNotNull(reply)
    }

    /** Wrong tries of [name] from [address] with the verifier of seed 2, which is never the right one for these accounts. */
    private fun wrongTries(name: String, address: String, times: Int) {
        repeat(times) { runBlocking { accountStore.verify(name, AccountFixtures.verifier(2), address) } }
    }

    /** The rows of one folded name in the wrong-password table, read straight from the table. */
    private fun rowsOf(name: String): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count(*) FROM signin_attempts WHERE username_lower = ?").use { statement ->
                statement.setString(1, name)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }
    }

    private class Collector : Handler() {
        val records = ArrayList<LogRecord>()
        override fun publish(record: LogRecord) {
            records.add(record)
        }
        override fun flush() {}
        override fun close() {}
    }

    /** Runs [block] with a handler on the unlock logger and returns every record the block wrote. */
    private fun captureUnlockLog(block: () -> Unit): List<LogRecord> {
        val collector = Collector()
        val logger = Logger.getLogger(loggerName)
        val oldLevel = logger.level
        logger.level = Level.ALL
        logger.addHandler(collector)
        try {
            block()
        } finally {
            logger.removeHandler(collector)
            logger.level = oldLevel
        }
        return collector.records
    }

    @Test
    fun `a successful unlock writes exactly one info line with the admin name and the folded username`() {
        val adminText = startAdmin()
        register("alice", 1)
        wrongTries("alice", addressA, 5)
        val records = captureUnlockLog {
            assertAnswer("unlock in capitals", postUnlock(adminText, nameBody("ALICE")), HttpStatusCode.NoContent, "")
        }
        assertEquals("sync-api: one log line for the unlock", 1, records.size)
        assertEquals("sync-api: the log level", Level.INFO, records[0].level)
        assertEquals("sync-api: the log line", "sync-api: admin root unlocked alice", records[0].message)
        assertFalse("sync-api: no token text in the log line", records[0].message.contains(adminText))
        assertFalse("sync-api: no address in the log line", records[0].message.contains(addressA))
    }

    @Test
    fun `a refused call writes no log line for 401 403 400 404 or 413`() {
        val adminText = startAdmin()
        val bobText = sessionToken(register("bob", 3))
        register("alice", 1)
        wrongTries("alice", addressA, 5)
        val records = captureUnlockLog {
            assertAnswer("no token", postUnlock(null, nameBody("alice")), HttpStatusCode.Unauthorized, adminUnauthorizedBody)
            assertAnswer("user session", postUnlock(bobText, nameBody("alice")), HttpStatusCode.Forbidden, adminForbiddenBody)
            assertAnswer("bad body", postUnlock(adminText, "{}"), HttpStatusCode.BadRequest, badRequestBody)
            assertAnswer("unknown name", postUnlock(adminText, nameBody("Nobody")), HttpStatusCode.NotFound, notFoundBody)
            assertAnswer("body over the cap", postUnlock(adminText, " ".repeat(4097)), HttpStatusCode.PayloadTooLarge, tooLargeBody)
        }
        assertEquals("sync-api: no log line for a refusal", 0, records.size)
    }

    @Test
    fun `a store failure at the token lookup answers the fixed 503 and writes no log line`() {
        val adminText = startAdmin()
        register("alice", 1)
        temp.closeKeepingFiles()
        val records = captureUnlockLog {
            val refused = postUnlock(adminText, nameBody("alice"))
            assertAnswer("failing token lookup", refused, HttpStatusCode.ServiceUnavailable, SyncRouteTestSupport.UNAVAILABLE_BODY)
            assertFalse("sync-api: no closed text in the body", refused.body.contains("closed"))
        }
        assertEquals("sync-api: no log line", 0, records.size)
    }

    @Test
    fun `a store failure in the clear answers the fixed 503 keeps the rows and writes no log line`() {
        val adminText = startAdmin()
        register("alice", 1)
        wrongTries("alice", addressA, 5)
        val rowsBefore = rowsOf("alice")
        val triggerSql =
            "CREATE TRIGGER forced_unlock_failure BEFORE DELETE ON signin_attempts " +
                "BEGIN SELECT RAISE(ABORT, 'forced'); END"
        runSql(temp, triggerSql)
        val records = captureUnlockLog {
            try {
                val refused = postUnlock(adminText, nameBody("alice"))
                assertAnswer("failing clear", refused, HttpStatusCode.ServiceUnavailable, SyncRouteTestSupport.UNAVAILABLE_BODY)
                assertFalse("sync-api: no trigger text in the body", refused.body.contains("forced"))
            } finally {
                runSql(temp, "DROP TRIGGER forced_unlock_failure")
            }
        }
        assertEquals("sync-api: the rows are kept", rowsBefore, rowsOf("alice"))
        assertEquals("sync-api: no log line", 0, records.size)
    }
}
