package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A delete of the training page that breaks off. The run is marked for the whole process and a worker drops an
 * exception, so every way out must end the run once: the page leaves the deleting step, shows a failure and takes the
 * next tap. Broken here: the server port, the account, the question whether a take runs, and a worker that refuses the
 * block. Real files in a temporary folder; no thread.
 */
class TrainingFlowBrokenDeleteTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val deletes = listOf(TrainingControl.ACTION_AGAIN_YES, TrainingControl.ACTION_EVERYTHING_YES)

    /** When set, the next read of the account throws. */
    private var accountBreaks: Boolean = false

    private fun account(): Long {
        if (accountBreaks) { accountBreaks = false; error("the account could not be read") }
        return TrainingFlowRig.ACCOUNT
    }

    private fun wiringOf(r: TrainingFlowRig, busy: () -> Boolean = { false }): TrainingWiring = TrainingWiring(
        filesDir = tmp.newFolder(),
        accountId = { account() },
        server = r.server,
        mic = r.sampleMic,
        io = r.io,
        install = UserModelInstall(r.take, r.slot, {}, {}, busy),
    )

    /** The idle training page with two wake recordings and a trained model. */
    private fun idlePage(): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.newFolder())
        r.seed(PhraseKind.WAKE, 2)
        r.trained = true
        r.toTrainingPage()
        return r
    }

    /** The page of [r] shows [failure] on the idle step, also when the screens are built again, and [yes] runs again. */
    private fun checkEnded(what: String, r: TrainingFlowRig, yes: String, failure: Int) {
        assertEquals("app: $yes stays on its step after $what", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: $yes does not tell the failure after $what", failure, r.train().failure)
        val removals: Int = r.slot.removals
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.main.drain()
        assertEquals("app: train again cannot be tapped after $what", TrainingControl.CONFIRM_AGAIN, r.train().confirm)
        r.flow.onAction(yes)
        r.settle()
        assertEquals("app: $yes does not run again after $what", removals + 1, r.slot.removals)
    }

    @Test
    fun `a server port that throws ends the delete with a failure and the page takes the next tap`() {
        for (yes in deletes) {
            val r = idlePage()
            r.server.duringDeleteSamples = { error("the server port broke") }
            r.flow.onAction(yes)
            r.settle()
            r.server.duringDeleteSamples = null
            checkEnded("a server port that throws", r, yes, TrainingControl.FAIL_DELETE_PENDING)
        }
    }

    @Test
    fun `an account that cannot be read ends the delete with a failure and the page takes the next tap`() {
        for (yes in deletes) {
            val r = TrainingFlowRig(tmp.newFolder())
            val flow = TrainingFlow(
                wiring = wiringOf(r),
                control = r.control,
                mic = r.mic,
                main = r.main,
                work = r.take,
                io = r.io,
                delayed = r.delayed,
                plainHttp = { false },
                installModel = { _, done -> done(UserModelInstallResult.Installed(false)) },
                usingTrained = { true },
            )
            flow.onAction(TrainingControl.ACTION_NEXT)
            flow.onAction(TrainingControl.ACTION_NEXT)
            r.settle()
            flow.onAction(yes)
            accountBreaks = true
            r.settle()
            assertEquals("app: $yes stays on its step when the account cannot be read", TrainingControl.STEP_IDLE, r.train().step)
            assertEquals("app: $yes does not tell that the account cannot be read", TrainingControl.FAIL_THIS_PHONE, r.train().failure)
            assertEquals("app: a model went out though the delete did not start", 0, r.slot.removals)
            flow.onAction(yes)
            r.settle()
            assertEquals("app: $yes does not run again", 1, r.slot.removals)
        }
    }

    @Test
    fun `a take worker that refuses the block ends each call with a failure`() {
        for (yes in deletes + TrainingControl.ACTION_STANDARD_YES) {
            val r = idlePage()
            r.take.submitError = IllegalStateException("the take worker refuses")
            r.flow.onAction(yes)
            r.take.submitError = null
            r.settle()
            checkEnded("a refused block", r, yes, TrainingControl.FAIL_THIS_PHONE)
        }
    }

    @Test
    fun `a server worker that refuses the block ends the delete with a failure`() {
        for (yes in deletes) {
            val r = idlePage()
            r.flow.onAction(yes)
            r.io.submitError = IllegalStateException("the server worker refuses")
            r.take.runAll()
            r.io.submitError = null
            r.settle()
            checkEnded("a refused server block", r, yes, TrainingControl.FAIL_THIS_PHONE)
        }
    }

    @Test
    fun `a broken question whether a take runs ends both calls`() {
        val r = TrainingFlowRig(tmp.newFolder())
        val calls = TrainingFlowDeletes(wiringOf(r, busy = { error("the take state could not be read") }), r.take, r.main)
        val answers: MutableList<Int> = ArrayList()
        calls.backToDefault { failed -> answers.add(failed) }
        r.settle()
        calls.everything { failed -> answers.add(failed) }
        r.settle()
        assertEquals("app: a call gives no answer", listOf(TrainingControl.FAIL_NOT_TURNED_ON, TrainingControl.FAIL_THIS_PHONE), answers)
        assertEquals("app: the run stays marked", null, calls.join { })
    }

    @Test
    fun `a saved job that cannot be forgotten is told and ends the run once`() {
        val r = TrainingFlowRig(tmp.newFolder())
        val atOnce = object : Background { override fun submit(block: () -> Unit) = block() }
        val wiring = TrainingWiring(
            filesDir = tmp.newFolder(),
            accountId = { account() },
            server = r.server,
            mic = r.sampleMic,
            io = r.io,
            install = UserModelInstall(atOnce, r.slot, {}, {}, { false }),
        )
        val answers: MutableList<Int> = ArrayList()
        accountBreaks = true
        TrainingFlowDeletes(wiring, atOnce, r.main).backToDefault { failed -> answers.add(failed) }
        r.settle()
        assertTrue("app: the exception under test did not happen", !accountBreaks)
        assertEquals("app: the job that stays saved is not told once", listOf(TrainingControl.FAIL_THIS_PHONE), answers)
    }
}
