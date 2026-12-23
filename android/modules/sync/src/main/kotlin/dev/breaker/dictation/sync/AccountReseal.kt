package dev.breaker.dictation.sync

import dev.breaker.dictation.core.port.RecordKeys
import kotlinx.coroutines.sync.Mutex

/**
 * Re-seals the account's older rows on the server with the current key after a password change.
 *
 * It needs no queue service, so it runs with sync off too. It lists the account's records through
 * [transport], seals each row below the current key version again through [keys] and sends it
 * through [uploader]. A row for which [isQueued] answers true is left alone. It reads no pull
 * cursor, stores nothing on the phone and sends no take of the phone.
 */
public class AccountReseal(
    transport: PullTransport,
    uploader: SyncUploader,
    keys: RecordKeys,
    isQueued: (String) -> Boolean,
) {
    private val migration = RecordMigration(transport, QueuedCheck(isQueued), uploader, keys)
    private val running = Mutex()

    /**
     * Runs one bounded pass and answers its numbers. Null means they are not known: another call of
     * this object is running, the key version is below 1, or the pass could not list the records.
     * It never throws.
     */
    public fun pass(): RekeyPassCounts? {
        if (!running.tryLock()) return null
        try {
            return migration.rekeyPass()
        } finally {
            running.unlock()
        }
    }

    /** The one queue read a re-seal pass makes; the pull applier's other members are not for it. */
    private class QueuedCheck(private val check: (String) -> Boolean) : QueueProbe {
        override fun isQueued(clientId: String): Boolean = check(clientId)

        override fun queuedIds(): List<String> =
            throw UnsupportedOperationException("a re-seal pass lists no queued ids")

        override fun dropQueuedSave(clientId: String): Unit =
            throw UnsupportedOperationException("a re-seal pass drops no queued row")
    }
}
