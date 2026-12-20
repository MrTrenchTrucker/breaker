package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.training.client.StoreResult
import dev.breaker.dictation.ui.TrainingControl
import java.io.File

/**
 * The flow under test with every port faked: a training wiring over a temporary folder, the two manual workers
 * (the take worker and the server worker), the manual main queue, and the recording fakes. [wavBytes] is the size
 * of every encoded sample; [fixedId] makes every stored sample take the same id, so the second store fails;
 * [scriptedIds] gives the ids of the first stored samples in order (the others are s0, s1, ... by count), so an id
 * can be made to sort before an earlier one.
 *
 * [levelsOnMic] puts a level tap between the capture and the take, with a level feed to [mic] that reads the flow's
 * recording state, the way the training screens build it.
 *
 * [settle] runs the workers and the main queue in the order the real threads would, with a bound. [restarted] makes a
 * second flow over the same wiring, as after an app restart. Not a test class.
 */
internal class TrainingFlowRig(
    root: File,
    wavBytes: Int = 3,
    fixedId: String? = null,
    private val scriptedIds: List<String> = emptyList(),
    levelsOnMic: Boolean = false,
) {
    val take = ManualBackground()
    val io = ManualBackground()
    val main = ManualMain()
    val control = FakeFlowControl()
    val mic = FakeFlowMic()
    val capture = FakeFlowCapture()
    val server = FakeFlowServer()
    val slot = FakeFlowSlot()
    val delayed = FakeFlowDelayed()
    val installed: MutableList<TrainedPhraseModel> = ArrayList()
    var installAnswer: UserModelInstallResult = UserModelInstallResult.Installed(false)
    var trained: Boolean = false
    var usingCalls: Int = 0
    var plain: Boolean = false
    var signedIn: Boolean = true

    private var counter: Int = 0
    private val ids: IdSource = IdSource {
        val n: Int = counter++
        fixedId ?: scriptedIds.getOrNull(n) ?: "s$n"
    }

    private val source: AudioSource = if (levelsOnMic) {
        LevelTap(capture, HomeLevelFeed(onLevel = { level -> mic.setLevel(level) }, main = main, isRecording = { flow.isRecording() }))
    } else {
        capture
    }

    val sampleMic = TrainingMic(source, {}, {}, {})
    val ends = TakeEndHandoff()

    init {
        ends.bind(sampleMic::onTakeEnded)
    }

    val wiring: TrainingWiring = TrainingWiring(
        filesDir = root,
        accountId = { if (signedIn) ACCOUNT else null },
        server = server,
        mic = sampleMic,
        io = io,
        install = UserModelInstall(take, slot, {}, {}, { false }),
        ids = { ids },
        wav = { object : WavEncoder {
            override fun encode(pcm: FloatArray): ByteArray = ByteArray(wavBytes)
        } },
    )

    val flow: TrainingFlow = newFlow()

    /** A new flow over the same wiring, as after an app restart: the new flow remembers no take. */
    fun restarted(): TrainingFlow = newFlow()

    private fun newFlow(): TrainingFlow = TrainingFlow(
        wiring = wiring,
        control = control,
        mic = mic,
        main = main,
        work = take,
        io = io,
        delayed = delayed,
        plainHttp = { plain },
        installModel = { model, done ->
            installed.add(model)
            done(installAnswer)
        },
        usingTrained = {
            usingCalls += 1
            trained
        },
    )

    /** Stores [count] samples of [kind] in the account's folder; every store must be answered Ok. */
    fun seed(kind: PhraseKind, count: Int) {
        val store = checkNotNull(wiring.session()) { "app: no session for the account" }.store
        repeat(count) {
            check(store.put(kind, FloatArray(4) { 0.5f }) is StoreResult.Ok<*>) { "app: a sample was not stored" }
        }
    }

    /** Saves [text] as the job id of the account, so a training job is pending. */
    fun saveJob(text: String) {
        checkNotNull(wiring.session()) { "app: no session for the account" }.store.saveJob(text)
    }

    /** Runs the take worker, the main queue, the server worker and the main queue again, until nothing is pending. */
    fun settle() {
        var passes = 0
        while (take.pending > 0 || io.pending > 0 || main.pending > 0) {
            passes += 1
            check(passes <= SETTLE_PASSES) { "app: the flow did not settle within $SETTLE_PASSES passes" }
            take.runAll()
            main.drain()
            io.runAll()
            main.drain()
        }
    }

    /** Runs the queued checks that are due, then the workers and the main queue until nothing is pending. */
    fun tick() {
        delayed.fire()
        settle()
    }

    /** The last recording page drawn. */
    fun record(): TrainingControl.RecordFacts = checkNotNull(control.records.lastOrNull()) { "app: no recording page was drawn" }

    /** The last training page drawn. */
    fun train(): TrainingControl.TrainFacts = checkNotNull(control.trains.lastOrNull()) { "app: no training page was drawn" }

    /** Moves the flow to the training page: the wake phrase, then the send phrase, then the training page. */
    fun toTrainingPage() {
        flow.onAction(TrainingControl.ACTION_NEXT)
        flow.onAction(TrainingControl.ACTION_NEXT)
        settle()
    }

    companion object {
        /** The account every rig signs in. */
        const val ACCOUNT: Long = 7L

        /** Upper bound on settle passes, so a block that keeps posting itself fails by name. */
        const val SETTLE_PASSES: Int = 50
    }
}
