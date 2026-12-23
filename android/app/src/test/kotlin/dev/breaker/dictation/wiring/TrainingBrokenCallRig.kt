package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import java.io.File

/**
 * A worker of the app as a test drives it: a block waits on [inner] until it runs, and a block that throws is dropped,
 * the way the app's serial worker drops it. [inner] refuses a block when its submitError is set.
 */
internal class DroppingWorker(private val inner: ManualBackground) : Background {
    override fun submit(block: () -> Unit) = inner.submit {
        try {
            block()
        } catch (e: Exception) {
            // Dropped, as the serial worker of the app does.
        }
    }
}

/**
 * The real flow over the real wiring in [root], on two workers that drop a block that throws. [accountBroken] makes every
 * read of the signed-in account throw, so the session cannot be asked for; [micBroken] makes the question whether a take
 * runs throw; [installBroken] makes the call that installs a model throw. The server, the pages, the main queue and the
 * scripted answers are those of [r]. Not a test class.
 */
internal class TrainingBrokenCallRig(root: File) {
    val r = TrainingFlowRig(root)
    private val work = DroppingWorker(r.take)
    private val io = DroppingWorker(r.io)
    var accountBroken: Boolean = false
    var micBroken: Boolean = false
    var installBroken: Boolean = false

    private val wiring = TrainingWiring(
        filesDir = root,
        accountId = { if (accountBroken) error("the account cannot be read") else TrainingFlowRig.ACCOUNT },
        server = r.server,
        mic = r.sampleMic,
        io = io,
        install = UserModelInstall(work, r.slot, {}, {}, { if (micBroken) error("the take state cannot be read") else false }),
    )

    val flow: TrainingFlow = newFlow()

    /** The screens built again over the same wiring. */
    fun newFlow(): TrainingFlow = TrainingFlow(
        wiring = wiring,
        control = r.control,
        mic = r.mic,
        main = r.main,
        work = work,
        io = io,
        delayed = r.delayed,
        plainHttp = { false },
        installModel = { _, done -> if (installBroken) error("the install cannot start") else done(UserModelInstallResult.Installed(false)) },
        usingTrained = { r.trained },
    )

    /** The idle training page with two recordings and a trained model. */
    fun idlePage(): TrainingBrokenCallRig {
        r.seed(PhraseKind.WAKE, 2)
        r.trained = true
        flow.onAction(TrainingControl.ACTION_NEXT)
        flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        return this
    }

    /** A job the server has done, whose model can be fetched. */
    fun finishedJob(): TrainingBrokenCallRig {
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        return this
    }

    /** One tap on [on]. A worker that refuses a block may throw out of the tap; the test looks at the page, not at the throw. */
    fun tap(name: String, on: TrainingFlow = flow) {
        try {
            on.onAction(name)
        } catch (e: RuntimeException) {
            // The page after the tap is what the test asserts.
        }
    }

    /** Runs the main queue; a throw out of a page redraw is left to the assertions about the page. */
    fun drainMain() {
        try {
            r.main.drain()
        } catch (e: RuntimeException) {
            // The page after the drain is what the test asserts.
        }
    }
}
