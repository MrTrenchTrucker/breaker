package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.VerifyResult
import dev.breaker.server.syncapi.db.TempDatabaseTest
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class Stop : CancellationException("the test stops the sweep")

/**
 * The server stops after each step of a delete. "Stops" is: the steps so far are done, then new objects
 * on the same database file, as after a restart.
 */
internal class AccountDeleteCrashTest : TempDatabaseTest() {

    private lateinit var rig: DeleteRig
    private var rootId = 0L
    private var targetId = 0L
    private lateinit var targetSession: String

    @Before
    fun setUp() {
        rig = DeleteRig(openTemp())
        val ids = rig.seed()
        rootId = ids.first
        targetId = ids.second
        targetSession = rig.session(targetId)
    }

    private fun restart(): DeleteRig = DeleteRig(reopen(rig.temp))

    private fun delete(on: DeleteRig): DeleteOutcome = runBlocking { on.deleter().delete(rootId, TARGET) }

    /** One run of the sweep from its start, stopped at its first pause. */
    private fun sweepOnce(on: DeleteRig): List<Duration> {
        val pauses = ArrayList<Duration>()
        try {
            runBlocking {
                runAccountDeleteSweep(on.deleter()) {
                    pauses.add(it)
                    throw Stop()
                }
            }
        } catch (_: Stop) {
            // The sweep never ends by itself.
        }
        return pauses
    }

    @Test
    fun `stopped after the sign-out the person can sign in and the admin can delete again`() {
        runBlocking { rig.store.begin(TARGET, rootId, trainingRefuses = false) }
        val after = restart()
        assertFalse("signed out", after.live(targetSession))
        val signIn = runBlocking { after.accounts.verify(TARGET, AccountFixtures.verifier(2)) }
        assertTrue("the password still works: $signIn", signIn is VerifyResult.Verified)
        assertEquals(DeleteOutcome.Deleted, delete(after))
    }

    @Test
    fun `stopped after a first round that reached one part the admin can delete again`() {
        rig.training.answer = { _, _ -> false }
        assertEquals(DeleteOutcome.TrainingUnavailable, delete(rig))
        val after = restart()
        assertTrue(after.exists(TARGET))
        assertEquals(DeleteOutcome.Deleted, delete(after))
    }

    @Test
    fun `stopped after the delete the sweep tells both parts that the account is gone`() {
        runBlocking { rig.store.delete(TARGET, targetId, rootId) }
        val after = restart()
        assertEquals("owed", listOf(targetId), after.unfinished())
        sweepOnce(after)
        assertEquals(listOf(targetId to true), after.speech.calls)
        assertEquals(listOf(targetId to true), after.training.calls)
        assertTrue(after.unfinished().isEmpty())
    }

    @Test
    fun `the sweep works at its start and then every five minutes`() {
        runBlocking { rig.store.delete(TARGET, targetId, rootId) }
        assertEquals(listOf(Duration.ofMinutes(5)), sweepOnce(rig))
        assertEquals("done before the first pause", listOf(targetId to true), rig.speech.calls)
    }

    @Test
    fun `stopped in the second round the sweep asks again`() {
        rig.training.answer = { _, gone -> !gone }
        assertEquals(DeleteOutcome.Finishing, delete(rig))
        val after = restart()
        assertEquals(listOf(targetId), after.unfinished())
        sweepOnce(after)
        assertEquals(listOf(targetId to true), after.training.calls)
        assertTrue(after.unfinished().isEmpty())
    }

    @Test
    fun `a note that could not be taken away is taken away by the sweep`() {
        rig.sql("CREATE TRIGGER broken BEFORE DELETE ON server_settings BEGIN SELECT RAISE(ABORT, 'broken'); END")
        assertEquals(DeleteOutcome.Finishing, delete(rig))
        rig.sql("DROP TRIGGER broken")
        val after = restart()
        assertEquals(listOf(targetId), after.unfinished())
        sweepOnce(after)
        assertTrue(after.unfinished().isEmpty())
    }

    @Test
    fun `a sweep that fails goes on to its next pause`() {
        rig.temp.db.close()
        assertEquals(1, sweepOnce(rig).size)
    }

    @Test
    fun `a sweep with training off again keeps the note`() {
        runBlocking { rig.store.delete(TARGET, targetId, rootId) }
        runBlocking { rig.deleter(TrainingPart.NotKnown).finishLeftovers() }
        assertEquals(listOf(targetId), rig.unfinished())
        assertTrue("training is not asked", rig.training.calls.isEmpty())
    }
}
