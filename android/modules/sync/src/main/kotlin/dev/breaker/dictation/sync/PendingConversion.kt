package dev.breaker.dictation.sync

import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.shared.api.SyncPush

/**
 * What the pending conversion did so far, as numbers only: never an id, never a text.
 * [skipped] counts each distinct bad row once. [retryAfterSeconds] is the Retry-After of the last
 * 429 it met, or null.
 */
internal class PendingCounts(
    val converted: Int,
    val unconvertible: Int,
    val failed: Int,
    val skipped: Int,
    val retryAfterSeconds: Int?,
    val aborted: Int = 0,
)

/** The list positions of the rows skipped in the last pass that decoded a list. No text, no id. */
internal class PendingSkips(val count: Int, val indices: List<Int>)

/** How one tried row ended. Only [STOP] ends the drain's pass. */
private enum class RowEnd { SAVED, NOT_CONVERTED, REFUSED_FOR_GOOD, CONFLICT, STOP }

/**
 * Converts the owner's still-sealed agent results, one bounded pass after each drain. The list comes
 * from the [PendingSealedTransport]; each row goes through [RecordKeys.convertSealed], so the box
 * key and the plaintext never reach this class, and the result is pushed as a NEW record (client id =
 * the row id, at the key version the port sealed at) by the same uploader the drain uses.
 *
 * A structurally bad list (a refusal of [PendingSealedDecoder]) counts one failure and converts
 * nothing. A row that fails its own checks is skipped, left untouched on the server, and counted
 * once: it is remembered by a fingerprint of its text, never by its id, so it can never hide a good
 * row with the same id. A row whose id waits in the queue is skipped (a local edit wins). A pass
 * tries at most [MAX_ATTEMPTS] rows. A row the port cannot convert, or whose upload is refused for
 * good (400, 413, 409), stays on the server and is counted; its id is remembered and it is not tried
 * again until the key version changes or the process restarts, so such rows at the head of the list
 * cannot starve the rows behind them. Each remembered set holds at most [MAX_MARKED] entries: a bad
 * row met when a set is full is still skipped and counted in that pass, but not remembered, so it is
 * counted again on every later pass; this stops the memory from growing without bound. A pass runs
 * only inside the drain lock. [convertAll] is the other walk, for the moment before a password
 * change.
 */
internal class PendingConversion(
    private val transport: PendingSealedTransport,
    private val queue: QueueProbe,
    private val uploader: SyncUploader,
    private val keys: RecordKeys,
) {
    private var lastVersion = 0
    private val badIds = HashSet<String>()
    private val badFingerprints = HashSet<Long>()
    private var lastSkipped: List<Int> = emptyList()
    private var converted = 0
    private var unconvertible = 0
    private var failed = 0
    private var skipped = 0
    private var retryAfterSeconds: Int? = null
    private var aborted = 0

    /** The numbers so far, a fresh copy on every read. */
    val counts: PendingCounts
        get() = PendingCounts(converted, unconvertible, failed, skipped, retryAfterSeconds, aborted)

    /** The positions of the rows skipped in the last pass that decoded a list, a fresh copy. */
    val skips: PendingSkips
        get() = PendingSkips(lastSkipped.size, lastSkipped.toList())

    /**
     * Runs one bounded pass. It never throws: anything thrown inside, the transport, the queue, the
     * port or the uploader, ends the pass, so the finished drain keeps its report.
     */
    fun pass() {
        try {
            passOnce()
        } catch (t: Throwable) {
            aborted++
        }
    }

    /**
     * Converts every waiting copy, for the moment right before a password change, which deletes
     * them all on the server. Every row of one list is tried, with no limit, rows remembered as bad
     * included. Answers how many copies can never be saved, so are lost by the change: a box the
     * port cannot convert (it does not open with the key, its body has the wrong form, it is too
     * large), an upload refused for good (400, 413) and a malformed entry of a good list. Answers
     * null when the change must not go ahead, for a fault that can pass: the phone holds no keys,
     * the list cannot be read, the port cannot tell, or an upload does not go through (no network,
     * 401, 403, 409, 429, a server failure). A row whose id waits in the queue needs nothing and is
     * not counted: the phone holds that take itself. It never throws.
     */
    fun convertAll(): Int? = try {
        convertEvery()
    } catch (t: Throwable) {
        null
    }

    private fun convertEvery(): Int? {
        if (keys.currentKeyVersion() < 1) return null
        val answer = transport.fetch()
        if (answer !is PullTransportResult.Answered || answer.status != OK_200) return null
        val list = PendingSealedDecoder.decode(answer.body)
        var lost = list.skipped.count { bad -> bad.id == null || !queue.isQueued(bad.id) }
        for (row in list.rows) {
            if (queue.isQueued(row.id)) continue
            var convertible: Boolean? = null
            when (attempt(row) { box -> convertible = keys.sealedConvertible(box) }) {
                RowEnd.SAVED -> Unit
                RowEnd.REFUSED_FOR_GOOD -> lost++
                // Only a plain no is a loss; a yes, or no answer at all, is a fault that can pass.
                RowEnd.NOT_CONVERTED -> if (convertible == false) lost++ else return null
                RowEnd.CONFLICT, RowEnd.STOP -> return null
            }
        }
        return lost
    }

    private fun passOnce() {
        val version = keys.currentKeyVersion()
        if (version < 1) return
        if (version != lastVersion) {
            lastVersion = version
            badIds.clear()
            badFingerprints.clear()
        }
        val answer = transport.fetch()
        if (answer !is PullTransportResult.Answered || answer.status != OK_200) return
        val list = try {
            PendingSealedDecoder.decode(answer.body)
        } catch (e: PendingSealedException) {
            failed++
            return
        }
        lastSkipped = list.skipped.map { it.index }
        for (bad in list.skipped) {
            if (bad.fingerprint in badFingerprints) continue
            skipped++
            remember(badFingerprints, bad.fingerprint)
        }
        var attempts = 0
        for (row in list.rows) {
            if (row.id in badIds || queue.isQueued(row.id)) continue
            if (attempts == MAX_ATTEMPTS) return
            attempts++
            if (attempt(row) == RowEnd.STOP) return
        }
    }

    /** Remembers [value] in [set] unless the set already holds [MAX_MARKED] entries. */
    private fun <T> remember(set: HashSet<T>, value: T) {
        if (set.size < MAX_MARKED) set.add(value)
    }

    /**
     * Converts and uploads one row and says how it ended. [onRefused] sees the box bytes, before
     * they are wiped, when the port cannot convert them.
     */
    private fun attempt(row: PendingRow, onRefused: (ByteArray) -> Unit = {}): RowEnd {
        val bytes = row.sealedBox
        val sealed = try {
            keys.convertSealed(row.id, bytes).also { if (it == null) onRefused(bytes) }
        } finally {
            bytes.fill(0)
        }
        if (sealed == null) {
            unconvertible++
            remember(badIds, row.id)
            return RowEnd.NOT_CONVERTED
        }
        val outcome = try {
            uploader.upload(SyncPush(row.id, sealed.keyVersion, sealed.encrypted, null))
        } catch (e: PermanentRefusalException) {
            return refusal(e, row.id)
        } catch (e: Exception) {
            UploadOutcome.FAILED
        }
        return when (outcome) {
            UploadOutcome.CONFIRMED -> {
                converted++
                RowEnd.SAVED
            }
            UploadOutcome.UNREACHABLE -> RowEnd.STOP
            UploadOutcome.FAILED -> stopFailed()
        }
    }

    /** What a refusal does: the drain's pass stops only at [RowEnd.STOP]. */
    private fun refusal(e: PermanentRefusalException, id: String): RowEnd {
        val forGood = PermanentRefusalException.isPermanentRefusal(e.status)
        if (forGood || e.status == PermanentRefusalException.CONFLICT_409) {
            // Permanent refusal (400, 413) or 409 conflict: count, remember id, and continue the pass.
            failed++
            remember(badIds, id)
            return if (forGood) RowEnd.REFUSED_FOR_GOOD else RowEnd.CONFLICT
        }
        if (e.status == PermanentRefusalException.RATE_LIMITED_429) {
            retryAfterSeconds = e.retryAfterSeconds
            return RowEnd.STOP
        }
        return stopFailed()
    }

    private fun stopFailed(): RowEnd {
        failed++
        return RowEnd.STOP
    }

    private companion object {
        /** The most rows one pass tries, so a drain never runs long. */
        const val MAX_ATTEMPTS = 50

        /** The most entries each remembered set holds. */
        const val MAX_MARKED = 10000
        const val OK_200 = 200
    }
}
