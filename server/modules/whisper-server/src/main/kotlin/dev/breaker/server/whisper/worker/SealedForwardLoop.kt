package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.jobs.SealedOutbox
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** How one pass ended: a clean pass, an unavailable intake, or a service key the intake refused. */
internal enum class PassEnd { CLEAN, UNAVAILABLE, BAD_KEY }

/** The counts of one pass. [full] is true when the pass read a whole batch. */
internal class PassResult(val sent: Int, val kept: Int, val dropped: Int, val ended: PassEnd, val full: Boolean)

/**
 * Forwards the sealed copies of the outbox to the sync-api intake, pass after pass, for as long as the
 * process runs. It runs as a child of the worker job, like the purge loop.
 *
 * Each pass drops the rows older than the retention, then hands the oldest rows over one at a time. The
 * intake's answer decides each row: a stored or already held row is deleted, a row the intake can never
 * take is deleted and counted, and a row that must wait is kept with one more attempt counted. A full
 * account only skips that account's other rows for the pass. After an account answered full the
 * pass reads on, leaving the full accounts out, up to a fixed number of reads; a pass in which no
 * account answered full reads exactly one batch, as before. An unavailable intake ends the pass and
 * lengthens the wait. A refused service key keeps every row and raises an alarm at most once an hour.
 * A [wake] cuts short the wait after a clean pass, so a new copy goes out at once. The longer wait
 * and the wait after a store failure run to their end.
 *
 * Only counts and fixed words are logged. The loop never reads the sealed text and never logs an
 * exception message. A store failure is a missed tick, and only a real cancel ends the loop.
 */
internal class SealedForwardLoop(
    private val outbox: SealedOutbox,
    private val handOff: SealedHandOff,
    private val nowMs: () -> Long,
    private val retentionMs: Long,
    private val retryMs: Long,
    private val pause: Pause = Pause.REAL,
    private val log: (String) -> Unit = ::logWorkerLine,
) {
    init {
        require(retentionMs > 0) { "whisper-server: the sealed retention must be positive, was $retentionMs" }
        require(retryMs > 0) { "whisper-server: the sealed retry interval must be positive, was $retryMs" }
    }

    // The time of the last service-key alarm in the current refusal episode; null when no episode is open.
    private var lastAlarmMs: Long? = null

    // Conflated: a wake sent during a pass or a wait that runs to its end is kept for the next
    // wait that a wake may cut short, and many wakes count as one.
    private val wakeUps: Channel<Unit> = Channel(Channel.CONFLATED)

    /** Tells the loop that the outbox has a new row. Safe from any thread and never blocks. */
    fun wake() {
        wakeUps.trySend(Unit)
    }

    /** Runs a pass at once, then one pass after each wait or wake, until a real cancel. */
    suspend fun run(): Nothing {
        var consecutive = 0
        while (true) {
            val result: PassResult? = try {
                passOnce()
            } catch (failure: Exception) {
                if (failure is CancellationException) {
                    currentCoroutineContext().ensureActive()
                } else {
                    log("sealed forward pass failed (${failure::class.simpleName})")
                }
                // A missed tick; the next one tries again.
                null
            }
            val waitMs: Long = if (result == null) {
                retryMs
            } else if (result.ended != PassEnd.CLEAN) {
                consecutive = minOf(consecutive + 1, MAX_SHIFT)
                backoffMs(consecutive)
            } else {
                consecutive = 0
                if (result.full && result.kept == 0) 0L else retryMs
            }
            val wait = Duration.ofMillis(waitMs)
            if (result != null && result.ended == PassEnd.CLEAN) {
                pauseOrWake(wait)
            } else {
                pause.pause(wait)
            }
        }
    }

    /** Waits for [duration] or for a wake, whichever comes first; the timer never outlives the call. */
    private suspend fun pauseOrWake(duration: Duration) {
        coroutineScope {
            // Undispatched: the pause is entered before a kept wake can end the wait.
            val timer = launch(start = CoroutineStart.UNDISPATCHED) { pause.pause(duration) }
            select<Unit> {
                timer.onJoin { }
                wakeUps.onReceive { }
            }
            timer.cancel()
        }
    }

    /** The wait after the [consecutive]-th pass in a row that ended on an unavailable or refused intake. */
    private fun backoffMs(consecutive: Int): Long {
        val doubled = retryMs * (1L shl minOf(consecutive, MAX_SHIFT))
        return minOf(doubled, retryMs * MAX_BACKOFF_FACTOR, maxOf(retryMs, BACKOFF_CEILING_MS))
    }

    /** One pass, in order: drop the old rows, read a batch, hand each row over, then log counts if anything happened. */
    internal suspend fun passOnce(): PassResult {
        var dropped = outbox.deleteOlderThan(nowMs() - retentionMs)
        val fullAccounts = HashSet<Long>()
        var sent = 0
        var kept = 0
        var badRequests = 0
        var ended = PassEnd.CLEAN
        var realAnswer = false
        var full = false
        var reads = 0
        while (reads < MAX_READS_PER_PASS) {
            reads += 1
            val rows = if (fullAccounts.isEmpty()) outbox.oldest(BATCH)
            else outbox.oldestExcluding(BATCH, fullAccounts.toList())
            full = full || rows.size == BATCH
            for (row in rows) {
                if (row.copy.accountId in fullAccounts) {
                    continue
                }
                val forwardId = row.copy.forwardId
                val answer = try {
                    handOff.send(row.copy)
                } catch (failure: Exception) {
                    // A cancel while this loop is still active is a failed attempt; a real cancel is rethrown.
                    if (failure is CancellationException) {
                        currentCoroutineContext().ensureActive()
                    }
                    HandOffAnswer.UNAVAILABLE
                }
                if (answer != HandOffAnswer.UNAVAILABLE && answer != HandOffAnswer.BAD_KEY) {
                    realAnswer = true
                }
                when (answer) {
                    HandOffAnswer.DELIVERED, HandOffAnswer.ALREADY_HELD -> {
                        outbox.delete(forwardId)
                        sent += 1
                    }
                    HandOffAnswer.NO_ACCOUNT, HandOffAnswer.TOO_LARGE, HandOffAnswer.BAD_REQUEST -> {
                        outbox.delete(forwardId)
                        dropped += 1
                        if (answer == HandOffAnswer.BAD_REQUEST) {
                            badRequests += 1
                        }
                    }
                    HandOffAnswer.ACCOUNT_FULL -> {
                        outbox.recordAttempt(forwardId)
                        kept += 1
                        fullAccounts.add(row.copy.accountId)
                    }
                    HandOffAnswer.UNAVAILABLE -> {
                        outbox.recordAttempt(forwardId)
                        kept += 1
                        ended = PassEnd.UNAVAILABLE
                    }
                    HandOffAnswer.BAD_KEY -> {
                        outbox.recordAttempt(forwardId)
                        ended = PassEnd.BAD_KEY
                    }
                }
                if (ended != PassEnd.CLEAN) {
                    break
                }
            }
            if (ended != PassEnd.CLEAN) break
            if (fullAccounts.isEmpty()) break
            if (rows.size < BATCH) break
            if (fullAccounts.size >= MAX_EXCLUDED_ACCOUNTS) break
        }
        // A real answer from the intake ends a refusal episode, so the next refusal alarms at once.
        if (realAnswer) {
            lastAlarmMs = null
        }
        // A refused key logs only when something was dropped; otherwise the alarm is the one line.
        val reported = if (ended == PassEnd.BAD_KEY) dropped > 0 else sent + kept + dropped > 0
        if (reported) {
            log("sealed forward: sent $sent, kept $kept, dropped $dropped")
        }
        if (badRequests > 0) {
            log("sealed forward: the intake refused the request shape for $badRequests sealed copies")
        }
        if (ended == PassEnd.BAD_KEY) {
            val since = lastAlarmMs
            val now = nowMs()
            if (since == null || now - since >= ALARM_INTERVAL_MS) {
                log("sealed forward: sync-api refused the service key; ${outbox.count()} sealed copies held")
                lastAlarmMs = now
            }
        }
        return PassResult(sent, kept, dropped, ended, full)
    }

    companion object {
        /** Rows read and handed over per pass. */
        const val BATCH: Int = 10

        /** Reads per pass: one initial plus at most three continuations after a full account. */
        const val MAX_READS_PER_PASS: Int = 4

        /** Mirrors the outbox exclusion bound; a pass can meet at most READS x BATCH distinct ones. */
        const val MAX_EXCLUDED_ACCOUNTS: Int = 64

        /** The wait never grows beyond this many base waits. */
        const val MAX_BACKOFF_FACTOR: Int = 8

        /** The longest wait after a failed pass, in milliseconds. */
        const val BACKOFF_CEILING_MS: Long = 3_600_000L

        /** The least time between two service-key alarms in one refusal episode, in milliseconds. */
        const val ALARM_INTERVAL_MS: Long = 3_600_000L

        /** The exponent of the backoff is capped here, so the shift never overflows. */
        private const val MAX_SHIFT: Int = 4
    }
}
