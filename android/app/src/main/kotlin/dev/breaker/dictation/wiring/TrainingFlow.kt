package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.training.client.BeginResult
import dev.breaker.dictation.training.client.FinishResult
import dev.breaker.dictation.ui.TrainingControl

/**
 * The state of the speech training screens: the page, the take and its note, the step and its failure, and the
 * confirmation before a destructive button. Ports reach the screens, microphone and server; answers are drawn on [main].
 * Recording runs on [work], server calls and the poll on [io]. While a server call runs (serverBusy) the mic, next,
 * start and delete taps are ignored and pages draw the last counts. A question and a delete are drawn first. No timer, no thread.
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
    private var shut: Boolean = false
    private var lost: Int = 0
    private var pending: Boolean = false
    private var cancelMark: Boolean = false
    private var lastCounts: TrainingCounts = TrainingCounts(0, 0, false)
    /** The take kept last, for delete last. After a restart no take is remembered. */
    private var lastKept: Pair<PhraseKind, String>? = null
    private val deletes: TrainingFlowDeletes = TrainingFlowDeletes(wiring, work, main)
    private val installs: TrainingFlowInstall = TrainingFlowInstall(wiring, main, io, installModel, ::showStep, ::jobAnswered)
    private val clock: TrainingPollClock = TrainingPollClock(delayed) { onPollDue() }

    /** Opens the screens: the training page with a check of the saved job when there is one, else the recording page for the wake phrase. */
    fun open() {
        shut = false; away = false
        if (serverBusy) { publish(); return }
        deletes.join(::joinedEnded)?.let { shown -> training = true; showDeleting(shown); return }
        clock.stop()
        if (pending) cancelMark = true
        if (recording) { recording = false; mic.setState(TileState.IDLE); work.submit { wiring.session()?.guided?.cancel() } }
        val read: OneAnswer<Pair<Boolean, TrainingCounts>?> = OneAnswer(main, null) { found ->
            val job: Boolean = found?.first ?: false
            lastCounts = found?.second ?: lastCounts
            training = job
            phrase = 1
            lastKept = null
            kept = false
            note = TrainingControl.NOTE_NONE
            confirm = TrainingControl.CONFIRM_NONE
            failure = TrainingControl.FAIL_NONE
            step = if (job) TrainingControl.STEP_CHECKING_EARLIER else TrainingControl.STEP_IDLE
            draw(lastCounts, step, failure)
            if (job && !serverBusy) poll()
        }
        read.on(work) { read.tell(Pair(wiring.session()?.store?.loadJob() != null, wiring.counts(usingTrained))) }
    }

    /** Back: the training page goes to the recording page and this returns true. The recording page and a server call that runs return false: the caller closes the screens, and opening them again shows the step that runs. */
    fun back(): Boolean {
        if (!training || serverBusy) return false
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
        val end: OneAnswer<Pair<FinishResult?, Throwable?>> = OneAnswer(main, Pair(null, null)) { take -> onFinished(take.first, take.second) }
        end.on(work) {
            val finished: FinishResult? = wiring.session()?.guided?.finish()
            val endFailure: Throwable? = wiring.lastEndFailure()
            if (endFailure != null && finished is FinishResult.Kept) wiring.session()?.guided?.discard(finished.kind, finished.id)
            end.tell(Pair(finished, endFailure))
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

    /** The screens close: a take that runs is cancelled, and the job is not asked again until they open. */
    fun closed() {
        shut = true; away = true; clock.stop()
        if (!recording) { if (pending) cancelMark = true; return }
        recording = false
        mic.setState(TileState.IDLE)
        work.submit { wiring.session()?.guided?.cancel() }
    }

    /** The screens pause: the queued check is taken back, and a server answer that lands meanwhile queues none. */
    fun paused() { away = true; clock.stop() }

    /** The screens resume: a job that is queued or running is asked once, unless a server call is running. */
    fun resumed() { away = shut; if (!shut && training && !serverBusy && jobWaits()) poll() }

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
            TrainingControl.ACTION_CANCEL -> ask(TrainingControl.CONFIRM_NONE)
            TrainingControl.ACTION_START -> startTraining()
            TrainingControl.ACTION_STANDARD -> ask(TrainingControl.CONFIRM_STANDARD)
            TrainingControl.ACTION_STANDARD_YES -> backToDefault()
            TrainingControl.ACTION_EVERYTHING -> ask(TrainingControl.CONFIRM_EVERYTHING)
            TrainingControl.ACTION_EVERYTHING_YES -> deleteEverything()
            TrainingControl.ACTION_AGAIN -> if (!serverBusy) ask(TrainingControl.CONFIRM_AGAIN)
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
            training = true; confirm = TrainingControl.CONFIRM_NONE
            if (jobWaits()) poll() else { step = TrainingControl.STEP_IDLE; failure = TrainingControl.FAIL_NONE }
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
        installs.start()
    }

    private fun poll() {
        serverBusy = true
        installs.poll()
    }

    private fun backToDefault() = deleting(TrainingControl.STEP_TO_STANDARD) { deletes.backToDefault { failed -> settle(TrainingControl.STEP_IDLE, failed) } }

    /** The training page's delete everything: the phone data, the server data and the installed model all go. */
    private fun deleteEverything() = deleting(TrainingControl.STEP_DELETING) { deletes.everything { failed -> settle(TrainingControl.STEP_IDLE, failed) } }

    /** Train again, confirmed: one delete everything. A clean delete opens the recording page at phrase one; a failed one stays on the training page, idle, because no finished training is left to show. */
    private fun trainAgain() = deleting(TrainingControl.STEP_DELETING) { deletes.everything { failed ->
        if (failed == TrainingControl.FAIL_NONE) { training = false; phrase = 1; kept = false; note = TrainingControl.NOTE_NONE; lastKept = null }
        settle(TrainingControl.STEP_IDLE, failed)
    } }

    /** Closes the question and draws the removal step [shown], then runs [start]. Ignored while a server call runs. */
    private fun deleting(shown: Int, start: () -> Unit) {
        if (serverBusy) return
        showDeleting(shown)
        start()
    }

    private fun showDeleting(shown: Int) {
        confirm = TrainingControl.CONFIRM_NONE; serverBusy = true
        showStep(shown, TrainingControl.FAIL_NONE)
    }

    /** The end of a delete that other screens started: a clean one opens these screens afresh, a failed one is shown. */
    private fun joinedEnded(failed: Int): Unit = if (failed == TrainingControl.FAIL_NONE) { serverBusy = false; open() } else settle(TrainingControl.STEP_IDLE, failed)

    private fun jobWaits(): Boolean = step == TrainingControl.STEP_QUEUED || step == TrainingControl.STEP_RUNNING

    /** The answer of a job call. A check of a waiting job that did not reach the server keeps the step, so the job is asked again, until too many in a row are lost: then the controls come back. The failure line says why. */
    private fun jobAnswered(newStep: Int, newFailure: Int) {
        lost = if (newFailure == TrainingControl.FAIL_TRY_LATER && jobWaits()) lost + 1 else 0
        settle(if (lost in 1 until TrainingPollClock.LOST_CHECKS) step else newStep, newFailure)
    }

    /** Ends a server call: clears the busy flag, then shows the step. A job that is queued or running is checked again at the interval. */
    private fun settle(newStep: Int, newFailure: Int) {
        if (isRemovalStep(step)) confirm = TrainingControl.CONFIRM_NONE
        serverBusy = false
        showStep(newStep, newFailure)
        if (training && !away && (newStep == TrainingControl.STEP_QUEUED || newStep == TrainingControl.STEP_RUNNING)) clock.arm() else clock.stop()
    }

    /** A queued check comes due: it asks for the job only while the training page is open, the job waits, and no server call runs. */
    private fun onPollDue() {
        if (!training || !jobWaits()) return
        if (serverBusy) clock.arm() else poll()
    }

    private fun showStep(newStep: Int, newFailure: Int) { step = newStep; failure = newFailure; publish() }

    /** Opens [question], or closes the open one, and draws it with the last counts: it changes no count, so it waits for no worker. */
    private fun ask(question: Int) { confirm = question; drawNow() }

    /** Reads the counts on the take worker and draws them with the step held at that moment; a server call, or a read that fails, draws the last counts instead. */
    private fun publish() {
        if (serverBusy) { drawNow(); return }
        val read: OneAnswer<TrainingCounts?> = OneAnswer(main, null) { counts -> lastCounts = counts ?: lastCounts; draw(lastCounts, step, failure) }
        read.on(work) { read.tell(wiring.counts(usingTrained)) }
    }

    private fun drawNow(shownStep: Int = step, shownFailure: Int = failure): Unit = main.post { draw(lastCounts, shownStep, shownFailure) }

    private fun draw(snapshot: TrainingCounts, shownStep: Int, shownFailure: Int) {
        if (training) {
            control.showTrain(trainFactsOf(snapshot, shownStep, shownFailure, plainHttp(), confirm))
        } else {
            control.showRecord(recordFactsOf(phrase, snapshot, recording, kept, note))
        }
    }
}
