package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.training.client.BeginResult
import dev.breaker.dictation.training.client.FetchResult
import dev.breaker.dictation.training.client.FinishResult
import dev.breaker.dictation.training.client.PollResult
import dev.breaker.dictation.training.client.TrainingClient
import dev.breaker.dictation.ui.TrainingControl

/**
 * The state of the speech training screens: the page, the take and its note, the step and its failure, and the
 * confirmation before a destructive button. Ports reach the screens, microphone and server; answers are drawn on [main].
 * Recording runs on [work], server calls and the poll on [io]. While a server call runs (serverBusy) the mic, next,
 * start and delete taps are ignored and pages draw the last counts. Nothing here starts a timer or a thread.
 */
internal class TrainingFlow(
    private val wiring: TrainingWiring,
    private val control: TrainingControl,
    private val mic: HomeMicPort,
    private val main: MainPost,
    private val work: Background,
    private val io: Background,
    private val plainHttp: () -> Boolean,
    private val installModel: (TrainedPhraseModel, (UserModelInstallResult) -> Unit) -> Unit,
    private val usingTrained: () -> Boolean,
) {
    private var training: Boolean = false
    private var phrase: Int = 1
    private var recording: Boolean = false
    private var kept: Boolean = false
    private var note: Int = TrainingControl.NOTE_NONE
    private var step: Int = TrainingControl.STEP_IDLE
    private var failure: Int = TrainingControl.FAIL_NONE
    private var confirm: Int = TrainingControl.CONFIRM_NONE
    private var serverBusy: Boolean = false
    private var pending: Boolean = false
    private var cancelMark: Boolean = false
    private var lastCounts: TrainingCounts = TrainingCounts(0, 0, false)
    /** The take kept last, for delete last. After a restart no take is remembered. */
    private var lastKept: Pair<PhraseKind, String>? = null
    private val deletes: TrainingFlowDeletes = TrainingFlowDeletes(wiring, work, main)

    /** Opens the screens: the training page with a check of the saved job when there is one, else the recording page for the wake phrase. */
    fun open() {
        if (serverBusy) { publish(); return }
        if (pending) cancelMark = true
        work.submit {
            val job: Boolean = wiring.session()?.store?.loadJob() != null
            val snapshot: TrainingCounts = counts()
            main.post {
                lastCounts = snapshot
                training = job
                phrase = 1
                lastKept = null
                kept = false
                if (recording) { recording = false; mic.setState(TileState.IDLE) }
                note = TrainingControl.NOTE_NONE
                confirm = TrainingControl.CONFIRM_NONE
                failure = TrainingControl.FAIL_NONE
                step = if (job) TrainingControl.STEP_CHECKING_EARLIER else TrainingControl.STEP_IDLE
                draw(snapshot, step, failure)
                if (job) poll()
            }
        }
    }

    /** Back: the training page goes to the recording page and this returns true. The recording page returns false: the caller closes the screens. */
    fun back(): Boolean {
        if (!training) return false
        training = false
        confirm = TrainingControl.CONFIRM_NONE
        publish()
        return true
    }

    /** The mic was tapped: starts one take of the current phrase on the take worker. */
    fun micTap() {
        if (recording || serverBusy) return
        if (!pending) cancelMark = false
        pending = true
        note = TrainingControl.NOTE_NONE
        kept = false
        val kind: PhraseKind = kindOf(phrase)
        work.submit {
            val begun: BeginResult? = wiring.session()?.guided?.begin(kind)
            main.post { onBegun(begun) }
        }
    }

    /** The check was tapped while a take runs: ends it on the take worker and judges it. */
    fun micStop() {
        if (!recording) return
        recording = false
        mic.setState(TileState.IDLE)
        work.submit {
            val finished: FinishResult? = wiring.session()?.guided?.finish()
            main.post { onFinished(finished) }
        }
    }

    /** The cross was tapped while a take runs: cancels it. */
    fun micCancel() {
        if (!recording) { if (pending) cancelMark = true; return }
        recording = false
        mic.setState(TileState.IDLE)
        work.submit { wiring.session()?.guided?.cancel() }
        publish()
    }

    /** The screens were left: a take that runs is cancelled. */
    fun closed() {
        if (!recording) { if (pending) cancelMark = true; return }
        recording = false
        mic.setState(TileState.IDLE)
        work.submit { wiring.session()?.guided?.cancel() }
    }

    /** The account clear ended a take outside the page: the page forgets it. Called from any thread; the state changes on [main]. */
    fun takeEndedByClear() {
        main.post { if (recording) { recording = false; mic.setState(TileState.IDLE); note = TrainingControl.NOTE_NONE; publish() } }
    }

    /** One tap of a page control: [name] is one of the ACTION_ constants. Other names are ignored. */
    fun onAction(name: String) {
        when (name) {
            TrainingControl.ACTION_TRY_AGAIN, TrainingControl.ACTION_KEEP -> { note = TrainingControl.NOTE_NONE; kept = false; publish() }
            TrainingControl.ACTION_DELETE_LAST -> deleteLast()
            TrainingControl.ACTION_NEXT -> next()
            TrainingControl.ACTION_CANCEL -> { confirm = TrainingControl.CONFIRM_NONE; publish() }
            TrainingControl.ACTION_START -> startTraining()
            TrainingControl.ACTION_STANDARD -> { confirm = TrainingControl.CONFIRM_STANDARD; publish() }
            TrainingControl.ACTION_STANDARD_YES -> backToDefault()
            TrainingControl.ACTION_EVERYTHING -> { confirm = TrainingControl.CONFIRM_EVERYTHING; publish() }
            TrainingControl.ACTION_EVERYTHING_YES -> deleteEverything()
            else -> Unit
        }
    }

    private fun onBegun(begun: BeginResult?) {
        pending = false
        if (cancelMark) {
            cancelMark = false
            if (begun == BeginResult.STARTED) { mic.setState(TileState.IDLE); work.submit { wiring.session()?.guided?.cancel() } }
            return
        }
        when (begun) {
            BeginResult.STARTED -> { recording = true; mic.setState(TileState.RECORDING) }
            BeginResult.AT_LIMIT -> note = TrainingControl.NOTE_NONE
            BeginResult.BUSY, BeginResult.SOURCE_FAILED, null -> note = TrainingControl.NOTE_MIC_NOT_STARTED
        }
        publish()
    }

    private fun onFinished(finished: FinishResult?) {
        kept = finished is FinishResult.Kept
        if (finished is FinishResult.Kept) lastKept = Pair(finished.kind, finished.id)
        note = noteOfFinish(finished)
        publish()
    }

    private fun next() {
        if (serverBusy) return
        note = TrainingControl.NOTE_NONE; kept = false
        if (phrase == 1) {
            phrase = 2
        } else {
            training = true; step = TrainingControl.STEP_IDLE; failure = TrainingControl.FAIL_NONE; confirm = TrainingControl.CONFIRM_NONE
        }
        publish()
    }

    /** Deletes one recording. The busy flag is held until the delete answers, so a second tap is ignored. */
    private fun deleteLast() {
        if (serverBusy) return
        serverBusy = true
        val remembered: String? = lastKept?.second
        lastKept = null
        deletes.lastTake(kindOf(phrase), remembered) { deleted ->
            serverBusy = false
            kept = false
            note = if (deleted) TrainingControl.NOTE_DELETED else TrainingControl.NOTE_DELETE_FAILED
            publish()
        }
    }

    private fun startTraining() {
        if (serverBusy) return
        confirm = TrainingControl.CONFIRM_NONE
        serverBusy = true
        showStep(TrainingControl.STEP_UPLOADING, TrainingControl.FAIL_NONE)
        io.submit {
            val client: TrainingClient? = wiring.session()?.client
            val outcome: TrainingOutcome = if (client == null) TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NOT_SIGNED_IN) else startOutcomeOf(client.startTraining())
            main.post { settle(outcome.step, outcome.failure) }
        }
    }

    private fun poll() {
        serverBusy = true
        io.submit {
            val client: TrainingClient? = wiring.session()?.client
            if (client == null) {
                main.post { settle(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NOT_SIGNED_IN) }
                return@submit
            }
            val polled: PollResult = client.pollJob()
            if (polled !is PollResult.Ready) {
                val outcome: TrainingOutcome = pollOutcomeOf(polled)
                main.post { settle(outcome.step, outcome.failure) }
                return@submit
            }
            main.post { showStep(TrainingControl.STEP_DONE, TrainingControl.FAIL_NONE) }
            fetchAndInstall(client)
        }
    }

    private fun fetchAndInstall(client: TrainingClient) {
        val fetched: FetchResult = client.fetchModel()
        if (fetched is FetchResult.Ready) {
            val model: TrainedPhraseModel = fetched.model
            main.post {
                showStep(TrainingControl.STEP_INSTALLING, TrainingControl.FAIL_NONE)
                installModel(model) { answer -> main.post { onInstalled(answer) } }
            }
            return
        }
        val outcome: TrainingOutcome = fetchOutcomeOf(fetched)
        main.post { settle(outcome.step, outcome.failure) }
    }

    private fun onInstalled(answer: UserModelInstallResult) {
        if (answer is UserModelInstallResult.Installed) {
            settle(TrainingControl.STEP_INSTALLED, TrainingControl.FAIL_NONE)
        } else {
            settle(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NOT_TURNED_ON)
        }
    }

    private fun backToDefault() {
        if (serverBusy) return
        confirm = TrainingControl.CONFIRM_NONE
        work.submit {
            wiring.backToDefault { removal ->
                val failed: Int = if (removal == UserModelRemoval.REMOVED) TrainingControl.FAIL_NONE else TrainingControl.FAIL_NOT_TURNED_ON
                main.post { showStep(TrainingControl.STEP_IDLE, failed) }
            }
        }
    }

    /** The training page's delete everything: the phone data, the server data and the installed model all go. */
    private fun deleteEverything() {
        if (serverBusy) return
        confirm = TrainingControl.CONFIRM_NONE
        serverBusy = true
        deletes.everything { deleted -> settle(TrainingControl.STEP_IDLE, everythingFailureOf(deleted)) }
    }

    /** Ends a server call: clears the busy flag, then shows the step. */
    private fun settle(newStep: Int, newFailure: Int) {
        serverBusy = false
        showStep(newStep, newFailure)
    }

    private fun showStep(newStep: Int, newFailure: Int) {
        step = newStep
        failure = newFailure
        publish()
    }

    /** Reads the counts on the take worker and draws them; while a server call runs it draws the last counts instead. */
    private fun publish() {
        val shownStep: Int = step
        val shownFailure: Int = failure
        if (serverBusy) { main.post { draw(lastCounts, shownStep, shownFailure) }; return }
        work.submit {
            val snapshot: TrainingCounts = counts()
            main.post { lastCounts = snapshot; draw(snapshot, shownStep, shownFailure) }
        }
    }

    private fun draw(snapshot: TrainingCounts, shownStep: Int, shownFailure: Int) {
        if (training) {
            control.showTrain(trainFactsOf(snapshot, shownStep, shownFailure, plainHttp(), confirm))
        } else {
            control.showRecord(recordFactsOf(phrase, snapshot, recording, kept, note))
        }
    }

    /** The stored counts and whether a trained model is installed. Read on the take worker. */
    private fun counts(): TrainingCounts {
        val guided = wiring.session()?.guided
        return TrainingCounts(guided?.progress(PhraseKind.WAKE)?.have ?: 0, guided?.progress(PhraseKind.SEND)?.have ?: 0, usingTrained())
    }

    private fun kindOf(phrase: Int): PhraseKind = if (phrase == 2) PhraseKind.SEND else PhraseKind.WAKE
}
