package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.ServerAddressMatch
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** What the slot holds, as the tile asks it. */
enum class KeptState { NONE, KEPT, TOO_LONG }

/** The two lines the tile shows for a failed take whose audio is kept, or too long to keep. */
object KeptSentences {
    const val KEPT: String = "Sending to the server failed. Tap here to send your last recording again."
    const val TOO_LONG: String = "Sending to the server failed. Your recording was too long to keep."
}

/**
 * The audio of the last take that failed at the server and that the phone did not take over, kept IN MEMORY
 * ONLY so one explicit tap can send it again. One slot, one process: it is never written to a file, a bundle,
 * the history or the sync queue, never logged, and nothing here outlives the process.
 *
 * - A take longer than [maxSamples] is not kept ([state] says [KeptState.TOO_LONG]).
 * - Nothing recorded in Local mode is kept: a take notes the mode when it begins and when it ends, and Local at
 *   either moment keeps its audio from ever being offered to the server, whatever mode follows.
 * - It ends, and the array is overwritten with zeros, when a newer take begins, a retry succeeds, the user
 *   signs out or cancels, the service goes off, the routing mode differs from the one at the keep, or the
 *   take is older than [maxAgeMs] (checked each time it is asked).
 * - A retry that fails again keeps the SAME array and the time of the first keep, so no audio lives past
 *   [maxAgeMs] in total. A retry that fails after a drop of its take keeps nothing.
 * - An array a retry is using is not zeroed under it: it is zeroed when the retry ends.
 * - A take belongs to the account it began under: [accountChanged] drops what is kept, and a take that began
 *   before it is never kept after it, however late it fails. A sign-out alone changes no account.
 * - An account is a server address and an account number, because every server counts its accounts from one. A take
 *   notes the address in use when it begins, and [signInAt] another address ends it like an account change. An address
 *   that moves without a sign-in ends nothing: the phone goes from one stored address to the next by itself.
 *
 * Every member is safe from any thread.
 */
class KeptTake(
    private val nowMs: () -> Long,
    private val mode: () -> SttMode,
    private val maxSamples: Int = MAX_SAMPLES,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val serverAddress: () -> String = { "" },
) {
    /** Whose take it is: the account changes and the sign-ins before its begin, the server address of that moment, and whether it is a [local] one. */
    private class Owner(val changes: Int, val signIns: Int, val address: String, val local: Boolean)

    private class Kept(val audio: FloatArray, val atMs: Long, val mode: SttMode, val owner: Owner)

    private val slot = AtomicReference<Kept?>(null)
    private val inRetry = AtomicReference<FloatArray?>(null)
    private val tooLong = AtomicBoolean(false)

    /** Counts the account changes of this process; no account id is held here. */
    private val changes = AtomicInteger(0)

    /** The server address of each sign-in of this process, in order. */
    private val signIns = CopyOnWriteArrayList<String>()
    private val lastTake = AtomicReference(Owner(0, 0, "", local = false))

    /** The owner of the take this thread is finishing, so a newer take on another thread cannot lend it its own. */
    private val finishing = ThreadLocal<Owner>()

    /** A take begins: it belongs to the account and the server of this moment. */
    fun takeBegins() {
        val changesBefore = changes.get()
        val signInsBefore = signIns.size  // the counts first: a sign-in during the read of the address then counts
        lastTake.set(Owner(changesBefore, signInsBefore, addressNow(), modeNow() == SttMode.LOCAL))
    }

    /** The calling thread finishes the take that began last. The mode of this moment chooses the engine, so it is noted too. */
    fun takeEnds() {
        val take = lastTake.get()
        finishing.set(Owner(take.changes, take.signIns, take.address, take.local || modeNow() == SttMode.LOCAL))
    }

    /** Another account takes over the phone: what is kept goes, and no take that began before is kept again. */
    fun accountChanged() {
        changes.incrementAndGet()
        clear()
    }

    /** Somebody signs in at [address], before the session is stored: a take of another server ends, whatever the account number. */
    fun signInAt(address: String) {
        signIns.add(address)
        if (inUse(lastTake.get())) current() else clear()
    }

    /** True when the account or the server changed since the take this thread is finishing began. */
    fun accountLeft(): Boolean = !inUse(ownerOfThisTake())

    private fun ownerOfThisTake(): Owner = finishing.get() ?: lastTake.get()

    /** True when no account change and no sign-in at another server came after [owner]. */
    private fun inUse(owner: Owner): Boolean =
        owner.changes == changes.get() && signIns.drop(owner.signIns).all { ServerAddressMatch.same(owner.address, it) }

    /**
     * Keeps [audio] of a failed take. The same array again (a failed retry) changes nothing, and neither does a
     * take whose account has left, a take of Local mode or a retry whose take is out of the slot.
     */
    fun keep(audio: FloatArray) {
        val old = slot.get()
        if (audio.isEmpty() || old?.audio === audio || accountLeft()) return
        if (ownerOfThisTake().local) return
        if (inRetry.get() === audio) return  // the slot let go of it: endRetry overwrites the array
        if (audio.size > maxSamples) {
            clear()
            tooLong.set(true)
            return
        }
        wipe(slot.getAndSet(Kept(audio, nowMs(), modeNow(), ownerOfThisTake())))
        tooLong.set(false)
    }

    /** Whether a take is kept, was too long to keep, or there is nothing. */
    fun state(): KeptState = when {
        current() != null -> KeptState.KEPT
        tooLong.get() -> KeptState.TOO_LONG
        else -> KeptState.NONE
    }

    /** The kept audio for a retry, marked as in use, or null when nothing is kept. Pair with [endRetry]. */
    fun beginRetry(): FloatArray? {
        val kept = current() ?: return null
        inRetry.set(kept.audio)
        return kept.audio
    }

    /** The retry is over: an array that left the slot meanwhile is zeroed now. */
    fun endRetry() {
        val used = inRetry.getAndSet(null) ?: return
        if (slot.get()?.audio !== used) used.fill(0.0f)
    }

    /** Drops the kept take and overwrites it with zeros. */
    fun clear() {
        wipe(slot.getAndSet(null))
        tooLong.set(false)
    }

    private fun current(): Kept? {
        val kept = slot.get() ?: return null
        val age = nowMs() - kept.atMs
        if (age < 0L || age > maxAgeMs || modeNow() != kept.mode || !inUse(kept.owner)) {
            clear()
            return null
        }
        return kept
    }

    private fun modeNow(): SttMode = try {
        mode()
    } catch (e: Exception) {
        SttMode.LOCAL
    }

    /** An address that cannot be read is blank, and a blank address is no server: the next sign-in ends the take. */
    private fun addressNow(): String = try {
        serverAddress()
    } catch (e: Exception) {
        ""
    }

    private fun wipe(kept: Kept?) {
        if (kept != null && inRetry.get() !== kept.audio) kept.audio.fill(0.0f)
    }

    companion object {
        /** 120 seconds at 16,000 samples a second: at most 7,680,000 bytes of audio are kept. */
        const val MAX_SAMPLES: Int = 1_920_000

        /** Five minutes. */
        const val MAX_AGE_MS: Long = 300_000L
    }
}

/**
 * The server engine as a take reaches it: a take whose account has left is not sent. It is asked right before the
 * engine reads the address and the key, because looking for the server can take seconds and the key read then is the
 * one of the next account.
 */
internal class OwnTakeEngine(
    private val inner: SttEngine,
    private val accountLeft: () -> Boolean,
) : SttEngine {
    override fun transcribe(request: SttRequest): SttResult =
        if (accountLeft()) SttResult.failure(SttError.OTHER, RunnerSentences.NOT_LISTENING) else inner.transcribe(request)
}
