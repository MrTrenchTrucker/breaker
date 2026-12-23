package dev.breaker.server.syncapi.passwordchange

import dev.breaker.server.syncapi.auth.readKeyColumns
import dev.breaker.server.syncapi.db.PendingInsertResult
import dev.breaker.server.syncapi.db.PendingSealedStore
import dev.breaker.server.syncapi.transcriptions.PushResult
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.CLIENT_ID
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.ENCRYPTED
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.OTHER_CLIENT_ID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a password change leaves of a waiting copy. A password change deletes every waiting
 * (pending-sealed) copy of the account, and the server cannot open or keep one. A copy that the
 * client converted into a history row beforehand is an ordinary record and stays. A copy that is
 * not converted goes and no history row holds its id. This is why the client converts every
 * waiting copy before it sends the change request. The order of those requests is the client's job;
 * these tests show what each order leaves on the server.
 */
internal class PasswordChangeConvertedCopyTest : PasswordChangeStoreTestBase() {

    private fun storeWaitingCopy(id: String) {
        val result = runBlocking {
            PendingSealedStore(temp.db).insert(alice, id, "sealed-$id", "2026-11-10T00:00:00.000Z")
        }
        assertEquals("sync-api: setup of the waiting copy $id", PendingInsertResult.Stored, result)
    }

    private fun waitingIds(): List<String> =
        runBlocking { PendingSealedStore(temp.db).list(alice) }.map { row -> row.id }

    /** The client's conversion as the server sees it: a push of the same id at the account's key version. */
    private fun convert(id: String) {
        val result = runBlocking { transcriptions.push(alice, id, 1, ENCRYPTED) }
        assertEquals("sync-api: the conversion push of $id", PushResult.Stored, result)
    }

    /** History rows of alice with [id], deleted records included. */
    private fun historyRowsWith(id: String): Long =
        inTransaction<Long>(temp) { connection ->
            val sql = "SELECT count(*) FROM transcriptions WHERE account_id = ? AND client_id = ?"
            connection.prepareStatement(sql).use { statement ->
                statement.setLong(1, alice)
                statement.setString(2, id)
                statement.executeQuery().use { rows ->
                    check(rows.next()) { "sync-api: no count row" }
                    rows.getLong(1)
                }
            }
        }

    @Test
    fun `a converted copy stays as a history row under its key version and the previous key is held`() {
        storeWaitingCopy(CLIENT_ID)
        assertEquals("sync-api: the copy waits before the conversion", listOf(CLIENT_ID), waitingIds())
        convert(CLIENT_ID)
        assertEquals("sync-api: the conversion takes the copy off the waiting list", emptyList<String>(), waitingIds())
        val request = newRequest()

        assertEquals("sync-api: key_version of Changed", 2, changed(change(alice, session.tokenId, request)).keyVersion)

        val history = runBlocking { transcriptions.list(alice) }
        assertEquals("sync-api: the history row is not deleted", listOf(CLIENT_ID), history.map { row -> row.clientId })
        assertEquals("sync-api: the row keeps its key version", 1, history.single().keyVersion)
        assertEquals("sync-api: the row keeps its body", ENCRYPTED, history.single().encrypted)
        assertArrayEquals(
            "sync-api: the previous wrapped key is held so the row can be sealed again",
            request.prevWrappedDek,
            readKeyColumns(temp, alice).prevWrappedDek,
        )
    }

    @Test
    fun `a copy that is not converted is gone after the change and no history row holds its id`() {
        storeWaitingCopy(CLIENT_ID)
        storeWaitingCopy(OTHER_CLIENT_ID)
        convert(CLIENT_ID)
        assertEquals("sync-api: the other copy waits before the change", listOf(OTHER_CLIENT_ID), waitingIds())

        changed(change(alice, session.tokenId, newRequest()))

        assertEquals("sync-api: the change deletes the waiting copy", emptyList<String>(), waitingIds())
        assertEquals("sync-api: no history row holds the lost id", 0L, historyRowsWith(OTHER_CLIENT_ID))
        assertEquals("sync-api: the converted copy has its history row", 1L, historyRowsWith(CLIENT_ID))
    }
}
