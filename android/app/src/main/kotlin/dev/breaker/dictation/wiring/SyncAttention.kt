package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.Clock
import java.util.concurrent.atomic.AtomicReference

/**
 * In-memory holder of what the sync worker reported about newly parked rows.
 *
 * Each report is the number of rows ONE drain parked (a per-drain count, not a total). The holder
 * keeps the latest report with its time, and a running sum of the rows reported since the process
 * started. It is lost on restart; the stored total lives in the queue database
 * (`QueuedSyncService.parkedCount`, which has no caller yet).
 *
 * Nothing reads this yet: a future screen will. No UI, no notification.
 */
class SyncAttention(
    private val clock: Clock,
) {

    private val state = AtomicReference<Snapshot?>(null)

    /** Records one drain's newly parked rows. A count of zero or less is ignored. */
    fun record(parkedCount: Int) {
        if (parkedCount <= 0) return
        val now = clock.nowEpochMillis()
        state.updateAndGet { Snapshot(parkedCount, now, (it?.newlyParkedThisProcess ?: 0) + parkedCount) }
    }

    /** The latest report and the running sum, or null before the first report. */
    fun snapshot(): Snapshot? = state.get()

    /** The running sum of newly parked rows reported since the process started. */
    fun total(): Int = state.get()?.newlyParkedThisProcess ?: 0

    /** The latest per-drain count, when it was recorded, and the sum since the process started. */
    data class Snapshot(
        val parkedCount: Int,
        val atMillis: Long,
        val newlyParkedThisProcess: Int,
    )
}
