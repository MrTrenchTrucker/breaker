package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.training.client.BeginResult
import dev.breaker.dictation.training.client.FinishResult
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
    private val delayed: DelayedPost,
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
    private var away: Boolean = false
    private var pending: Boolean = false
    private var cancelMark: Boolean = false
    private var lastCounts: TrainingCounts = TrainingCounts(0, 0, false)
    /** The take kept last, for delete last. After a restart no take is remembered. */
    private var lastKept: Pair<PhraseKind, String>? = null
    private val deletes: TrainingFlowDeletes = TrainingFlowDeletes(wiring, work, main)
    private val installs: TrainingFlowInstall = TrainingFlowInstall(wiring, main, io, installModel, ::showStep, ::settle)
    private val clock: TrainingPollClock = TrainingPollClock(delayed) { onPollDue() }

    /** Opens the screens: the training page with a check of the saved job when there is one, else the recording page for the wake phrase. */
    fun open() {
        if (serverBusy) { publish(); return }
        clock.stop()
        if (pending) cancelMark = true
        if (recording) { recording = false; mic.setState(TileState.IDLE); work.submit { wiring.session()?.guided?.cancel() } }
        work.submit {
            val job: Boolean = wiring.session()?.store?.loadJob() != null
            val snapshot: TrainingCounts = wiring.counts(usingTrained)
            main.post {
                lastCounts = snapshot
                training = job
                phrase = 1
                lastKept = null
                kept = false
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
        clock.stop()
        confirm = TrainingControl.CONFIRM_NONE
        publish()
        return true
    }

    /** The mic was tapped: starts one take of the current phrase on the take worker. */
    fun micTap() {
        if (recording || pending || serverBusy) return
        cancelMark = false
        note = TrainingControl.NOTE_NONE
        kept = false
        val kind: PhraseKind = kindOf(phrase)
        work.submit {
            var begun: BeginResult? = null
            try {
                begun = wiring.session()?.guided?.begin(kind)
            } finally {
                main.post { onBegun(begun) }
            }
        }
        pending = true
    }

    /** The check was tapped while a take runs: ends it on the take worker and judges it. */
    fun micStop() {
        if (!recording) return
        recording = false
        mic.setState(TileState.IDLE)
        work.submit {
            val finished: FinishResult? = wiring.session()?.guided?.finish()
            val endFailure: Throwable? = wiring.lastEndFailure()
            if (endFailure != null && finished is FinishResult.Kept) wiring.session()?.guided?.discard(finished.kind, finished.id)
            main.post { onFinished(finished, endFailure) }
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
        clock.stop()
        if (!recording) { if (pending) cancelMark = true; return }
        recording = false
        mic.setState(TileState.IDLE)
        work.submit { wiring.session()?.guided?.cancel() }
    }

    /** The screens pause: the queued check is taken back, and a server answer that lands meanwhile queues none. */
    fun paused() { away = true; clock.stop() }

    /** The screens resume: a job that is queued or running is asked once, unless a server call is running. */
    fun resumed() { away = false; if (training && !serverBusy && (step == TrainingControl.STEP_QUEUED || step == TrainingControl.STEP_RUNNING)) poll() }

    /** Whether a training take is recording at this moment. Read on [main], where the flag changes, so a level feed reads it there. */
    fun isRecording(): Boolean = recording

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
            TrainingControl.ACTION_AGAIN -> { if (!serverBusy) { confirm = TrainingControl.CONFIRM_AGAIN; publish() } }
            TrainingControl.ACTION_AGAIN_YES -> trainAgain()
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
            BeginResult.SOURCE_FAILED -> note = noteOfStartFailure(wiring.lastStartFailure())
            BeginResult.BUSY, null -> note = TrainingControl.NOTE_MIC_NOT_STARTED
        }
        publish()
    }

    private fun onFinished(finished: FinishResult?, failure: Throwable?) {
        val endNote: Int? = noteOfEndFailure(failure)
        kept = finished is FinishResult.Kept && endNote == null
        if (finished is FinishResult.Kept && endNote == null) lastKept = Pair(finished.kind, finished.id)
        note = endNote ?: noteOfFinish(finished)
        publish()
    }

    private fun next() {
        if (serverBusy || pending) return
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
        installs.poll()
    }

    private fun backToDefault() {
        if (serverBusy) return
        confirm = TrainingControl.CONFIRM_NONE
        deletes.backToDefault { failed -> showStep(TrainingControl.STEP_IDLE, failed) }
    }

    /** The training page's delete everything: the phone data, the server data and the installed model all go. */
    private fun deleteEverything() {
        if (serverBusy) return
        confirm = TrainingControl.CONFIRM_NONE
        serverBusy = true
        deletes.everything { deleted -> settle(TrainingControl.STEP_IDLE, everythingFailureOf(deleted)) }
    }

    /** Train again, confirmed: one delete everything. A clean delete opens the recording page at phrase one; a failed one stays on the training page. */
    private fun trainAgain() {
        if (serverBusy) return
        confirm = TrainingControl.CONFIRM_NONE
        serverBusy = true
        deletes.everything { deleted ->
            val failed: Int = everythingFailureOf(deleted)
            if (failed == TrainingControl.FAIL_NONE) {
                training = false; phrase = 1; kept = false; note = TrainingControl.NOTE_NONE; lastKept = null
                settle(TrainingControl.STEP_IDLE, failed)
            } else {
                settle(if (step == TrainingControl.STEP_IDLE) TrainingControl.STEP_IDLE else TrainingControl.STEP_DONE, failed)
            }
        }
    }

    /** Ends a server call: clears the busy flag, then shows the step. A job that is queued or running is checked again at the interval. */
    private fun settle(newStep: Int, newFailure: Int) {
        serverBusy = false
        showStep(newStep, newFailure)
        if (training && !away && (newStep == TrainingControl.STEP_QUEUED || newStep == TrainingControl.STEP_RUNNING)) clock.arm() else clock.stop()
    }

    /** A queued check comes due: it asks for the job only while the training page is open, the job waits, and no server call runs. */
    private fun onPollDue() {
        if (!training || (step != TrainingControl.STEP_QUEUED && step != TrainingControl.STEP_RUNNING)) return
        if (serverBusy) clock.arm() else poll()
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
            val snapshot: TrainingCounts = wiring.counts(usingTrained)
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

    private fun kindOf(phrase: Int): PhraseKind = if (phrase == 2) PhraseKind.SEND else PhraseKind.WAKE
}
