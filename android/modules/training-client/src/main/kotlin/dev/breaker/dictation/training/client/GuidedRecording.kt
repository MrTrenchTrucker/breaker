package dev.breaker.dictation.training.client

import dev.breaker.dictation.core.model.PhraseKind

/**
 * How many samples one phrase holds, counted as the client counts them: the distinct ids stored on the phone plus
 * the ids the server confirmed. [have] is that count.
 */
data class KindProgress(val kind: PhraseKind, val have: Int) {
    /** A training run may start for this phrase (at least [SampleCounts.MIN_PER_PHRASE]). */
    val canTrain: Boolean get() = have >= SampleCounts.MIN_PER_PHRASE

    /** The suggested count is reached ([SampleCounts.DEFAULT_PER_PHRASE]). */
    val reachedDefault: Boolean get() = have >= SampleCounts.DEFAULT_PER_PHRASE

    /** No more samples are taken: the server keeps at most [SampleCounts.MAX_PER_PHRASE] and answers 409 for one more. */
    val atLimit: Boolean get() = have >= SampleCounts.MAX_PER_PHRASE
}

/** What [GuidedRecording.begin] answered. */
enum class BeginResult { STARTED, AT_LIMIT, BUSY, SOURCE_FAILED }

/** What [GuidedRecording.finish] answered. */
sealed interface FinishResult {
    /** The take was judged usable and stored under [id]; [progress] is the count after it. */
    data class Kept(val kind: PhraseKind, val id: String, val progress: KindProgress) : FinishResult

    /** The take was not kept, for the typed [reason]. Nothing was stored. */
    data class Rejected(val reason: RejectReason) : FinishResult

    /** The take was usable but the phrase reached its limit while it ran. Nothing was stored. */
    data object AtLimit : FinishResult

    /** The take was usable but could not be stored. */
    data object StoreFailed : FinishResult
}

/**
 * The state of the guided recording of phrase samples, with no screen and no word: one take at a time over a
 * [PhraseRecorder] and a [SampleStore], and the rule of 10 to 20 samples per phrase ([SampleCounts]).
 *
 * The phone refuses a sample past the limit itself, because nothing else does before the server answers 409.
 * A take that was cancelled or not kept stores nothing; samples already stored stay until training starts or
 * [discard] removes them. The recorder's source is a plain [dev.breaker.dictation.core.port.AudioSource]; whoever
 * builds this class decides what the source does around the microphone (the app wraps it so idle listening lets go
 * first and comes back after).
 *
 * Not synchronised: one caller (one worker) drives it, as the store requires. Built and unit-tested, not tried
 * on a phone.
 */
class GuidedRecording(private val recorder: PhraseRecorder, private val store: SampleStore) {

    /** The phrase being recorded, or null when no take runs. */
    var recordingKind: PhraseKind? = null
        private set

    /** The count of [kind]: distinct stored ids and confirmed ids, as the client counts them. */
    fun progress(kind: PhraseKind): KindProgress =
        KindProgress(kind, (store.list(kind).toSet() + store.confirmed(kind)).size)

    /** Every phrase holds at least [SampleCounts.MIN_PER_PHRASE] samples, so a training run may start. */
    fun readyToTrain(): Boolean = PhraseKind.entries.all { progress(it).canTrain }

    /** The ids stored on the phone for [kind], sorted, for a review. */
    fun storedIds(kind: PhraseKind): List<String> = store.list(kind)

    /** Starts one take of [kind]. A phrase at its limit, or a take already running, never reaches the recorder. */
    fun begin(kind: PhraseKind): BeginResult {
        if (recordingKind != null) return BeginResult.BUSY
        if (progress(kind).atLimit) return BeginResult.AT_LIMIT
        return when (recorder.start(kind)) {
            RecorderStart.STARTED -> {
                recordingKind = kind
                BeginResult.STARTED
            }
            RecorderStart.ALREADY_RECORDING -> BeginResult.BUSY
            RecorderStart.SOURCE_FAILED -> BeginResult.SOURCE_FAILED
        }
    }

    /** Ends the take, judges it and stores it when it is usable. With no take running nothing is touched. */
    fun finish(): FinishResult {
        val kind = recordingKind ?: return FinishResult.Rejected(RejectReason.NOT_RECORDING)
        recordingKind = null
        return when (val result = recorder.finish()) {
            is RecordResult.Rejected -> FinishResult.Rejected(result.reason)
            is RecordResult.Accepted -> keep(kind, result)
        }
    }

    /** Ends the take and drops what it recorded. With no take running nothing is touched. */
    fun cancel() {
        if (recordingKind == null) return
        recordingKind = null
        recorder.finish()
    }

    /** Deletes one stored sample. Its id stays counted when the server already confirmed it (no per-sample server delete exists). */
    fun discard(kind: PhraseKind, id: String): StoreResult<Unit> = store.deleteOne(kind, id)

    private fun keep(kind: PhraseKind, accepted: RecordResult.Accepted): FinishResult {
        if (progress(kind).atLimit) return FinishResult.AtLimit
        return when (val stored = store.put(kind, accepted.sample.pcm)) {
            is StoreResult.Ok -> FinishResult.Kept(kind, stored.value, progress(kind))
            else -> FinishResult.StoreFailed
        }
    }
}
