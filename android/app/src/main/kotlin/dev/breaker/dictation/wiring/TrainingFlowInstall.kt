package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.training.client.FetchResult
import dev.breaker.dictation.training.client.PollResult
import dev.breaker.dictation.training.client.TrainingClient
import dev.breaker.dictation.ui.TrainingControl

/**
 * The job start, the job poll and the model fetch and install of the training page, split out of [TrainingFlow] to keep it under the line cap.
 * Server and fetch calls run on [io]; answers are drawn on [main] through the callbacks the flow passes in. The flow holds
 * the busy flag before [start] and [poll], and [settle] clears it. A call that throws, or that the worker
 * refuses, is settled once as one that did not reach the server (see [OneAnswer]): without an answer the page would keep its
 * step and its busy flag.
 */
internal class TrainingFlowInstall(
    private val wiring: TrainingWiring,
    private val main: MainPost,
    private val io: Background,
    private val installModel: (TrainedPhraseModel, (UserModelInstallResult) -> Unit) -> Unit,
    private val showStep: (Int, Int) -> Unit,
    private val settle: (Int, Int) -> Unit,
) {
    /** Sends the recordings and starts the job on [io]. */
    fun start() = answered { end ->
        val client: TrainingClient? = wiring.session()?.client
        end.tell(if (client == null) NOT_SIGNED_IN else startOutcomeOf(client.startTraining()))
    }

    /** Runs [call] on [io] with the one answer that settles the page; when it breaks, the page settles on idle with the try-later line. */
    private fun answered(call: (OneAnswer<TrainingOutcome>) -> Unit) {
        val end: OneAnswer<TrainingOutcome> = OneAnswer(main, NOT_REACHED) { outcome -> settle(outcome.step, outcome.failure) }
        end.on(io) { call(end) }
    }

    /** Reads the saved job on [io]; when it is ready, fetches its model and installs it. The fetch can take minutes, so it has the step of its own. */
    fun poll() {
        answered { end ->
            val session: TrainingSession? = wiring.session()
            val client: TrainingClient? = session?.client
            if (client == null) {
                end.tell(NOT_SIGNED_IN)
                return@answered
            }
            val polled: PollResult = client.pollJob()
            if (polled !is PollResult.Ready) {
                end.tell(pollOutcomeOf(polled))
                return@answered
            }
            main.post { showStep(TrainingControl.STEP_DONE, TrainingControl.FAIL_NONE) }
            main.post { showStep(TrainingControl.STEP_INSTALLING, TrainingControl.FAIL_NONE) }
            fetchAndInstall(client, session?.accountId, end)
        }
    }

    private fun fetchAndInstall(client: TrainingClient, account: Long?, end: OneAnswer<TrainingOutcome>) {
        val fetched: FetchResult = client.fetchModel()
        if (fetched is FetchResult.Ready) {
            val model: TrainedPhraseModel = fetched.model
            if (wiring.signedInAccount() != account) {
                end.tell(TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE))
                return
            }
            main.post { end.guard(NOT_TURNED_ON) { installModel(model) { answer -> end.tell(outcomeOfInstall(answer)) } } }
            return
        }
        end.tell(fetchOutcomeOf(fetched))
    }

    private fun outcomeOfInstall(answer: UserModelInstallResult): TrainingOutcome =
        if (answer is UserModelInstallResult.Installed) TrainingOutcome(TrainingControl.STEP_INSTALLED, TrainingControl.FAIL_NONE) else NOT_TURNED_ON

    private companion object {
        /** A call that broke before an answer came. */
        val NOT_REACHED: TrainingOutcome = TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_TRY_LATER)
        val NOT_SIGNED_IN: TrainingOutcome = TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NOT_SIGNED_IN)
        /** A model that could not be installed. */
        val NOT_TURNED_ON: TrainingOutcome = TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NOT_TURNED_ON)
    }
}

/**
 * The interval check of a job that is queued or running. One check is queued at a time on the main thread
 * through [delayed]: [arm] takes back the check queued earlier and queues the next one, and [stop] takes the queued one
 * back. [onDue] runs on the main thread when a queued check comes due.
 */
internal class TrainingPollClock(private val delayed: DelayedPost, private val onDue: () -> Unit) {
    private var queued: PostHandle? = null

    /** Queues one check after [INTERVAL_MS]. A check queued by an earlier call is taken back first. */
    fun arm() {
        queued?.cancel()
        queued = delayed.postDelayed(INTERVAL_MS) {
            queued = null
            onDue()
        }
    }

    /** Takes back the queued check, so that no check runs. */
    fun stop() {
        queued?.cancel()
        queued = null
    }

    companion object {
        /** The time from one check of the job to the next, in milliseconds. */
        const val INTERVAL_MS: Long = 5_000L

        /** How many checks in a row may miss the server: the last of them ends the asking and gives the page its controls back. */
        const val LOST_CHECKS: Int = 3
    }
}
