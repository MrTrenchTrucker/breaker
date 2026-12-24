package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.Role
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.TokenFixtures
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SIGNED_OUT = "did not answer, so the account is still there, but signed out. Try again."
private const val UNAVAILABLE = """{"error":"unavailable","message":"The service is unavailable, try again later"}"""
private const val NOT_FOUND = """{"error":"not_found","message":"Account not found"}"""
private const val DELETED = """{"status":"deleted"}"""

/** The answers once the checks are passed: which part failed, what changed meanwhile, and the end. */
internal class AccountDeleteAnswerTest : TempDatabaseTest() {

    private lateinit var rig: DeleteRig
    private var rootId = 0L
    private var targetId = 0L
    private lateinit var admin: String
    private lateinit var targetSession: String
    private val lines = ArrayList<String>()
    private val logger = Logger.getLogger("dev.breaker.server.syncapi.accountdelete")
    private val capture = object : Handler() {
        override fun publish(record: LogRecord) {
            lines.add(record.message)
        }

        override fun flush() = Unit

        override fun close() = Unit
    }

    @Before
    fun setUp() {
        rig = DeleteRig(openTemp())
        val ids = rig.seed()
        rootId = ids.first
        targetId = ids.second
        admin = rig.session(rootId)
        targetSession = rig.session(targetId)
        logger.addHandler(capture)
    }

    @After
    fun tearDown() {
        logger.removeHandler(capture)
    }

    private fun delete(deleter: AccountDeleter = rig.deleter()) = rig.post(admin, deleteBody(TARGET), deleter)

    private fun stillThereSignedOut() {
        assertTrue("the account stays", rig.exists(TARGET))
        assertFalse("its session is ended", rig.live(targetSession))
        assertTrue("nothing is owed", rig.unfinished().isEmpty())
        assertTrue("nothing is logged as deleted", lines.isEmpty())
    }

    @Test
    fun `a speech queue that does not answer keeps the account`() {
        rig.speech.answer = { _, _ -> false }
        assertEquals(
            503 to """{"error":"speech_queue_unavailable","message":"The speech queue $SIGNED_OUT"}""",
            delete(),
        )
        stillThereSignedOut()
    }

    @Test
    fun `a training server that does not answer keeps the account`() {
        rig.training.answer = { _, _ -> false }
        assertEquals(
            503 to """{"error":"training_unavailable","message":"The training server $SIGNED_OUT"}""",
            delete(),
        )
        stillThereSignedOut()
    }

    @Test
    fun `both parts not answering has its own answer`() {
        rig.speech.answer = { _, _ -> false }
        rig.training.answer = { _, _ -> false }
        assertEquals(
            503 to """{"error":"server_parts_unavailable","message":"The speech queue and the training server $SIGNED_OUT"}""",
            delete(),
        )
        stillThereSignedOut()
    }

    @Test
    fun `a database that fails at the sign-out answers 503 and changes nothing`() {
        rig.sql("CREATE TRIGGER broken BEFORE UPDATE ON tokens BEGIN SELECT RAISE(ABORT, 'broken'); END")
        val before = rig.rows()
        assertEquals(503 to UNAVAILABLE, delete())
        assertEquals(before, rig.rows())
        assertTrue(rig.speech.calls.isEmpty())
    }

    @Test
    fun `a database that fails at the delete answers 503 and deletes nothing`() {
        rig.sql("CREATE TRIGGER broken BEFORE DELETE ON accounts BEGIN SELECT RAISE(ABORT, 'broken'); END")
        assertEquals(503 to UNAVAILABLE, delete())
        stillThereSignedOut()
    }

    @Test
    fun `an account that is gone by the time of the delete answers 404`() {
        rig.speech.answer = { id, _ ->
            rig.sql("DELETE FROM accounts WHERE id = $id")
            true
        }
        assertEquals(404 to NOT_FOUND, delete())
    }

    @Test
    fun `a name that went to another account is not deleted`() {
        rig.speech.answer = { id, _ ->
            rig.sql("DELETE FROM accounts WHERE id = $id")
            rig.register(TARGET, 7)
            true
        }
        assertEquals(404 to NOT_FOUND, delete())
        assertTrue("the new account stays", rig.exists(TARGET))
    }

    @Test
    fun `an account made admin during the first round is not deleted`() {
        rig.speech.answer = { id, _ ->
            TokenFixtures.setRole(rig.temp, id, Role.ADMIN)
            true
        }
        assertEquals(409 to """{"error":"is_admin","message":"Take away the admin role first."}""", delete())
        assertTrue(rig.exists(TARGET))
    }

    @Test
    fun `a caller who lost the admin role during the first round deletes nothing`() {
        rig.speech.answer = { _, _ ->
            TokenFixtures.setRole(rig.temp, rootId, Role.USER)
            true
        }
        assertEquals(403 to """{"error":"forbidden","message":"Admin role required"}""", delete())
        assertTrue(rig.exists(TARGET))
    }

    @Test
    fun `a second round that fails answers 202 and the sweep finishes`() {
        rig.training.answer = { _, gone -> !gone }
        assertEquals(202 to """{"status":"finishing"}""", delete())
        assertFalse(rig.exists(TARGET))
        assertEquals(listOf(targetId), rig.unfinished())
        rig.training.answer = { _, _ -> true }
        kotlinx.coroutines.runBlocking { rig.deleter().finishLeftovers() }
        assertTrue(rig.unfinished().isEmpty())
    }

    @Test
    fun `a delete asks each part twice and leaves nothing owed`() {
        assertEquals(200 to DELETED, delete())
        assertEquals(listOf(targetId to false, targetId to true), rig.speech.calls)
        assertEquals(listOf(targetId to false, targetId to true), rig.training.calls)
        assertFalse(rig.exists(TARGET))
        assertTrue(rig.unfinished().isEmpty())
    }

    @Test
    fun `training that never held anything is not asked`() {
        assertEquals(200 to DELETED, delete(rig.deleter(TrainingPart.NeverUsed(null))))
        assertTrue(rig.training.calls.isEmpty())
    }

    @Test
    fun `the log line names the admin and the number and not the deleted name`() {
        delete()
        assertEquals(listOf("sync-api: admin root deleted account $TARGET_ID"), lines)
    }

    @Test
    fun `the service key is in no answer and no log line`() {
        val key = "key-that-must-stay-inside"
        val unreachable = EraseClient("http://127.0.0.1:1/internal/v1/account-erase", key, tries = 1)
        val answer = delete(rig.deleter(speechPart = unreachable))
        assertEquals(503, answer.first)
        assertFalse(answer.second.contains(key))
        assertTrue(lines.none { it.contains(key) })
    }
}
