package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.stt.ondevice.UserInstall
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer
import dev.breaker.dictation.ui.TrainingControl
import java.security.MessageDigest

/** Records every page the flow draws, in order. Not a test class: the flow tests read its lists. */
internal class FakeFlowControl : TrainingControl {
    val records: MutableList<TrainingControl.RecordFacts> = ArrayList()
    val trains: MutableList<TrainingControl.TrainFacts> = ArrayList()
    var refreshes: Int = 0
    var onAction: ((String) -> Unit)? = null

    override fun bind(onAction: (String) -> Unit) {
        this.onAction = onAction
    }

    override fun showRecord(facts: TrainingControl.RecordFacts) {
        records.add(facts)
    }

    override fun showTrain(facts: TrainingControl.TrainFacts) {
        trains.add(facts)
    }

    override fun refresh() {
        refreshes += 1
    }
}

/** Records every state the mic is pushed, in order. */
internal class FakeFlowMic : HomeMicPort {
    val states: MutableList<TileState> = ArrayList()
    val levels: MutableList<Float> = ArrayList()

    override fun setState(state: TileState) {
        states.add(state)
    }

    override fun setLevel(level: Float) {
        levels.add(level)
    }
}

/**
 * A microphone source that keeps the listener it is started with, so a test feeds frames by hand. [failStart], when set,
 * is thrown by start. Every start and every stop is counted.
 */
internal class FakeFlowCapture : AudioSource {
    var listener: AudioListener? = null
    var starts: Int = 0
    var stops: Int = 0
    var failStart: RuntimeException? = null

    override fun start(listener: AudioListener) {
        failStart?.let { throw it }
        starts += 1
        this.listener = listener
    }

    override fun stop() {
        stops += 1
        listener = null
    }

    /** Delivers one frame to the running take, as the capture thread would. */
    fun frame(samples: FloatArray) {
        checkNotNull(listener) { "app: no take is running, so no frame can be delivered" }.onFrame(samples)
    }
}

/**
 * A training server with one scripted answer per call. Every call is recorded by name in [calls]; [duringDeleteSamples]
 * runs inside the samples delete, while that server call is in flight.
 */
internal class FakeFlowServer : TrainingServer {
    val calls: MutableList<String> = ArrayList()
    var upload: TrainingResult<Unit> = TrainingResult.Ok(Unit)
    var start: TrainingResult<JobId> = TrainingResult.Ok(JobId("job-1"))
    var status: TrainingResult<JobStatus> = TrainingResult.Ok(JobStatus.Running)
    var download: TrainingResult<ModelReply> = TrainingResult.Unavailable
    var deleteSamples: TrainingResult<Unit> = TrainingResult.Ok(Unit)
    var deleteModel: TrainingResult<Unit> = TrainingResult.Ok(Unit)
    var duringDeleteSamples: (() -> Unit)? = null
    var duringDownload: (() -> Unit)? = null

    override fun uploadSample(kind: PhraseKind, sampleId: String, wav: ByteArray): TrainingResult<Unit> {
        calls.add("upload")
        return upload
    }

    override fun startJob(): TrainingResult<JobId> {
        calls.add("start")
        return start
    }

    override fun jobStatus(job: JobId): TrainingResult<JobStatus> {
        calls.add("status")
        return status
    }

    override fun downloadModel(job: JobId, kind: PhraseKind): TrainingResult<ModelReply> {
        calls.add("download")
        duringDownload?.invoke()
        return download
    }

    override fun deleteMySamples(): TrainingResult<Unit> {
        calls.add("delete samples")
        duringDeleteSamples?.invoke()
        return deleteSamples
    }

    override fun deleteMyModel(): TrainingResult<Unit> {
        calls.add("delete model")
        return deleteModel
    }
}

/**
 * A delayed port with no real time. Each post is kept until [fire] runs it, and a cancel takes it back. [delays] lists the
 * delay of every post in order. Not a test class.
 */
internal class FakeFlowDelayed : DelayedPost {
    private class Entry(val block: () -> Unit) : PostHandle {
        var cancelled: Boolean = false
        override fun cancel() { cancelled = true }
    }

    private var entries: MutableList<Entry> = ArrayList()
    val delays: MutableList<Long> = ArrayList()

    /** The posts that are not cancelled and have not run. */
    val live: Int get() = entries.count { !it.cancelled }

    override fun postDelayed(delayMs: Long, block: () -> Unit): PostHandle {
        val entry = Entry(block)
        entries.add(entry)
        delays.add(delayMs)
        return entry
    }

    /** Runs each post that is not cancelled, once. A post that posts again waits for the next [fire]. */
    fun fire() {
        val due: List<Entry> = entries.filter { !it.cancelled }
        entries = ArrayList()
        for (entry in due) entry.block()
    }
}

/** The installed user model slot: counts removals and answers the removal with [removed]. */
internal class FakeFlowSlot : UserKeywordSlot {
    var removed: Boolean = true
    var removals: Int = 0

    override fun install(model: TrainedPhraseModel): UserInstall = UserInstall.Installed("digest", false)

    override fun remove(): Boolean {
        removals += 1
        return removed
    }
}

/** SHA-256 of [bytes] as 64 lower case hex characters, computed here so the test does not use the module's internal helper. */
internal fun fakeSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** A model reply that passes every check of the verifier: the digest and the size match the bytes, the count is positive. */
internal fun fakeModelReply(bytes: ByteArray = ByteArray(16) { 1.toByte() }, samplesUsed: Int = 10): ModelReply = ModelReply(
    sha256 = fakeSha256(bytes),
    sizeBytes = bytes.size.toLong(),
    samplesUsed = samplesUsed,
    bytes = bytes,
)
