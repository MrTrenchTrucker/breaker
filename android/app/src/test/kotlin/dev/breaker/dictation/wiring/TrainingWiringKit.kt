package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.stt.ondevice.UserInstall
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.StoreResult
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer
import java.io.File

/**
 * The parts the two training wiring test classes share: a signed-in account that a test can change, an event list,
 * a recording server, a recording model slot, two manual workers and a wiring built over them. Not a test class.
 */
internal class TrainingWiringKit(val root: File) {
    val events: MutableList<String> = ArrayList()
    val takeWorker = ManualBackground()
    val io = ManualBackground()
    val server = KitServer(events)
    val slot = KitSlot(events)
    var account: Long? = 7L
    var busy = false
    private var sampleCounter = 0

    fun addressed(id: Long, base: String = "https://server.example"): AddressedSession =
        AddressedSession(base, AuthSession("user-$id", "name-$id", "token-$id", UserRole.USER, emptySet(), id))

    /** What the auth service answers: the signed-in account with the configured server address, or nothing. */
    fun supplier(base: String = "https://server.example"): () -> AddressedSession? = { account?.let { addressed(it, base) } }

    fun wiring(): TrainingWiring = TrainingWiring(
        filesDir = root,
        accountId = { account },
        server = server,
        mic = TrainingMic(KitSource(events), {}, {}, {}),
        io = io,
        install = UserModelInstall(takeWorker, slot, {}, {}, { busy }),
        ids = { IdSource { "s${sampleCounter++}" } },
        wav = { object : WavEncoder { override fun encode(pcm: FloatArray): ByteArray = ByteArray(3) } },
    )

    /** Runs both workers until neither has a block left. */
    fun runAll() {
        var rounds = 0
        while (takeWorker.pending > 0 || io.pending > 0) {
            rounds += 1
            check(rounds < 20) { "app: the two workers did not settle" }
            takeWorker.runAll()
            io.runAll()
        }
    }

    fun store(w: TrainingWiring) = checkNotNull(w.session()).store

    /** Stores one sample for the account the wiring now serves and answers its id. */
    fun put(w: TrainingWiring, kind: PhraseKind = PhraseKind.WAKE): String =
        (store(w).put(kind, FloatArray(4) { 0.5f }) as StoreResult.Ok).value

    fun folderOf(id: Long): File = File(File(root, TRAINING_FOLDER), id.toString())
}

internal class KitSource(private val events: MutableList<String>) : AudioSource {
    override fun start(listener: AudioListener) {
        events.add("source start")
    }

    override fun stop() {
        events.add("source stop")
    }
}

/** A server that answers the two deletes as told and every other call as unavailable. */
internal class KitServer(private val events: MutableList<String>) : TrainingServer {
    var samples: TrainingResult<Unit> = TrainingResult.Ok(Unit)
    var model: TrainingResult<Unit> = TrainingResult.Ok(Unit)

    override fun uploadSample(kind: PhraseKind, sampleId: String, wav: ByteArray): TrainingResult<Unit> = TrainingResult.Unavailable

    override fun startJob(): TrainingResult<JobId> = TrainingResult.Unavailable

    override fun jobStatus(job: JobId): TrainingResult<JobStatus> = TrainingResult.Unavailable

    override fun downloadModel(job: JobId, kind: PhraseKind): TrainingResult<ModelReply> = TrainingResult.Unavailable

    override fun deleteMySamples(): TrainingResult<Unit> {
        events.add("server samples")
        return samples
    }

    override fun deleteMyModel(): TrainingResult<Unit> {
        events.add("server model")
        return model
    }
}

internal class KitSlot(private val events: MutableList<String>) : UserKeywordSlot {
    var removed = true

    override fun install(model: TrainedPhraseModel): UserInstall = UserInstall.Installed("digest", false)

    override fun remove(): Boolean {
        events.add("model remove")
        return removed
    }
}
