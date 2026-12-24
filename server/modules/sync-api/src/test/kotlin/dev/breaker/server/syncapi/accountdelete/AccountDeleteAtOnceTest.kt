package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.Role
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.tokens.TokenFixtures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Things that happen while a delete runs: a second delete, a late upload, a caller who goes away. */
internal class AccountDeleteAtOnceTest : TempDatabaseTest() {

    private lateinit var rig: DeleteRig
    private var rootId = 0L
    private var targetId = 0L

    @Before
    fun setUp() {
        rig = DeleteRig(openTemp())
        val ids = rig.seed()
        rootId = ids.first
        targetId = ids.second
    }

    private fun admins(): Long =
        inTransaction(rig.temp) { TestDatabases.longs(it, "SELECT count(*) FROM accounts WHERE role = 'admin'").single() }

    @Test
    fun `two admins who delete each other at once both stay with their sessions`() {
        val other = rig.admin("other", 5)
        val mine = rig.session(rootId)
        val theirs = rig.session(other)
        val outcomes = runBlocking {
            val first = async(Dispatchers.Default) { rig.deleter().delete(rootId, "other") }
            val second = async(Dispatchers.Default) { rig.deleter().delete(other, "root") }
            listOf(first.await(), second.await())
        }
        assertEquals(listOf(DeleteOutcome.IsAdmin, DeleteOutcome.IsAdmin), outcomes)
        for ((caller, name) in listOf(other to "root", rootId to "other")) {
            assertEquals(DeleteOutcome.IsAdmin, runBlocking { rig.deleter().delete(caller, name) })
        }
        assertTrue(rig.live(mine) && rig.live(theirs))
        assertEquals(2L, admins())
    }

    @Test
    fun `an admin who lost the role cannot delete the admin who took it`() {
        val other = rig.admin("other", 5)
        TokenFixtures.setRole(rig.temp, other, Role.USER)
        assertEquals(DeleteOutcome.NotAdmin, runBlocking { rig.deleter().delete(other, "root") })
        assertTrue(rig.exists("root"))
    }

    @Test
    fun `taking a role away and deleting while the other deletes leaves one admin`() {
        val other = rig.admin("other", 5)
        runBlocking {
            val first = async(Dispatchers.Default) {
                TokenFixtures.setRole(rig.temp, other, Role.USER)
                rig.deleter().delete(rootId, "other")
            }
            val second = async(Dispatchers.Default) { rig.deleter().delete(other, "root") }
            assertEquals(DeleteOutcome.Deleted, first.await())
            val refused = second.await()
            assertTrue("$refused", refused == DeleteOutcome.IsAdmin || refused == DeleteOutcome.NotAdmin)
        }
        assertTrue(rig.exists("root"))
        assertEquals(1L, admins())
    }

    @Test
    fun `two deletes of one account at once end with it gone and no failure`() {
        rig.speech.answer = { _, _ ->
            delay(50)
            true
        }
        val outcomes = runBlocking {
            val first = async { rig.deleter().delete(rootId, TARGET) }
            val second = async { rig.deleter().delete(rootId, TARGET) }
            listOf(first.await(), second.await())
        }
        assertTrue("$outcomes", DeleteOutcome.Deleted in outcomes)
        val allowed = setOf(DeleteOutcome.Deleted, DeleteOutcome.Finishing, DeleteOutcome.NotFound)
        assertTrue("$outcomes", allowed.containsAll(outcomes))
        assertFalse(rig.exists(TARGET))
        assertTrue(rig.unfinished().isEmpty())
    }

    @Test
    fun `an upload that lands after the first round is removed by the second`() {
        var recordings = 1
        val part = FakePart { _, gone ->
            recordings = 0
            // The token check came before the delete, and the body arrives late.
            if (!gone) recordings = 1
            true
        }
        assertEquals(DeleteOutcome.Deleted, runBlocking { rig.deleter(speechPart = part).delete(rootId, TARGET) })
        assertEquals(0, recordings)
    }

    @Test
    fun `a caller who goes away does not leave the delete half done`() {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        rig.speech.answer = { _, gone ->
            if (!gone) {
                asked.complete(Unit)
                answer.await()
            }
            true
        }
        runBlocking {
            withTimeout(20_000) {
                val call = launch { rig.deleter().delete(rootId, TARGET) }
                asked.await()
                launch {
                    delay(50)
                    answer.complete(Unit)
                }
                call.cancelAndJoin()
            }
        }
        assertFalse(rig.exists(TARGET))
        assertTrue(rig.unfinished().isEmpty())
    }
}
