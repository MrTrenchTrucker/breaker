package dev.breaker.dictation.history

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.port.Clock
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * A tombstone held across a re-save of its id never travels to the server (#62).
 *
 * A save clears only the user's own tombstone (`StoreResaveClearsUserTombstoneTest`). A REMOTE
 * or RETENTION tombstone is held while the row under the same id is live again. Held is only
 * safe because those tombstones never travel: the start-up backfill reads
 * `pendingTombstoneIds` and `pendingTombstoneIdsAfter`, and both list USER tombstones only. If
 * either listed a held tombstone, sync would queue a delete for a row the user just saved, the
 * danger #62 describes. These tests drive the store through its own calls, on the in-memory
 * database and on the JVM twin on a real SQL engine.
 */
class StoreHeldTombstonesNeverTravelTest {

    private val now = Instant.parse("2026-06-30T12:00:00Z").toEpochMilli()
    private val clock = Clock { now }

    /** A creation time before the 30-day cutoff, so a purge at [now] removes the row. */
    private val expired = Instant.parse("2026-05-01T12:00:00Z").toEpochMilli()

    private fun aTranscription(id: String, createdAt: Long = now) = Transcription(
        id = id,
        text = "ten-four, good buddy",
        source = TranscriptionSource.LOCAL,
        model = "small.en",
        durationMs = 900,
        createdAt = createdAt,
    )

    /** Runs [body] once on a fresh in-memory store and once on a fresh JVM twin on a fresh engine. */
    private fun onBothDatabases(body: (SqliteHistoryStore) -> Unit) {
        body(SqliteHistoryStore(InMemoryHistoryDatabase(), clock))
        DesktopSqlite().use { engine ->
            body(SqliteHistoryStore(JdbcHistoryDatabase(engine), clock))
        }
    }

    /** Every id the backfill would walk: page 1, then every page after it, one id per page. */
    private fun everyIdTheBackfillWalks(store: SqliteHistoryStore): List<String> {
        val walked = mutableListOf<String>()
        var page = store.pendingTombstoneIds(1)
        while (page.isNotEmpty()) {
            walked += page
            page = store.pendingTombstoneIdsAfter(page.last(), 1)
        }
        return walked
    }

    @Test
    fun `a remote tombstone held across a re-save is never offered for travel`() {
        onBothDatabases { store ->
            store.save(aTranscription("remote-again"))
            store.applyRemoteDelete("remote-again", now)
            store.save(aTranscription("remote-again"))
            store.save(aTranscription("mine"))
            store.delete("mine")

            assertEquals(listOf("remote-again"), store.list(10).map { it.id })
            assertEquals(
                "the remote tombstone is held while its row is live",
                listOf(Tombstone.Reason.REMOTE),
                store.pendingTombstones(10).filter { it.id == "remote-again" }.map { it.reason },
            )
            val walked = everyIdTheBackfillWalks(store)
            assertFalse(
                "a held REMOTE tombstone must never be offered for travel, or sync deletes a live row: walked $walked",
                "remote-again" in walked,
            )
            assertEquals("the user's own tombstone still travels", listOf("mine"), walked)
        }
    }

    @Test
    fun `a retention tombstone held across a re-save is never offered for travel`() {
        onBothDatabases { store ->
            store.save(aTranscription("aged-again", createdAt = expired))
            assertEquals(1, store.purgeExpired(now).purged)
            store.save(aTranscription("aged-again"))
            store.save(aTranscription("mine"))
            store.delete("mine")

            assertEquals(listOf("aged-again"), store.list(10).map { it.id })
            assertEquals(
                "the retention tombstone is held while its row is live",
                listOf(Tombstone.Reason.RETENTION),
                store.pendingTombstones(10).filter { it.id == "aged-again" }.map { it.reason },
            )
            val walked = everyIdTheBackfillWalks(store)
            assertFalse(
                "a held RETENTION tombstone must never be offered for travel, or sync deletes a live row: walked $walked",
                "aged-again" in walked,
            )
            assertEquals("the user's own tombstone still travels", listOf("mine"), walked)
        }
    }
}
