package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.training.client.FetchResult
import dev.breaker.dictation.training.client.PollResult
import dev.breaker.dictation.training.client.TrainingClient
import dev.breaker.dictation.ui.TrainingControl

/**
 * The job poll and the model fetch and install of the training page, split out of [TrainingFlow] to keep it under the line cap.
 * Server and fetch calls run on [io]; answers are drawn on [main] through the callbacks the flow passes in. The flow holds
 * the busy flag before [poll], and [settle] clears it.
 */
internal class TrainingFlowInstall(
    private val wiring: TrainingWiring,
    private val main: MainPost,
    private val io: Background,
    private val installModel: (TrainedPhraseModel, (UserModelInstallResult) -> Unit) -> Unit,
    private val showStep: (Int, Int) -> Unit,
    private val settle: (Int, Int) -> Unit,
) {
    /** Reads the saved job on [io]; when it is ready, fetches its model and installs it. */
    fun poll() {
        io.submit {
            val session: TrainingSession? = wiring.session()
            val client: TrainingClient? = session?.client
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
            fetchAndInstall(client, session?.accountId)
        }
    }

    private fun fetchAndInstall(client: TrainingClient, account: Long?) {
        val fetched: FetchResult = client.fetchModel()
        if (fetched is FetchResult.Ready) {
            val model: TrainedPhraseModel = fetched.model
            if (wiring.signedInAccount() != account) {
                main.post { settle(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE) }
                return
            }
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
}
