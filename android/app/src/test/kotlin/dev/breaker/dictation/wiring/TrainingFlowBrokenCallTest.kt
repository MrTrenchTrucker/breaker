package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.PhraseModel
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The other calls of the training screens whose work breaks: the start, the check of a job, the fetch and the install of
 * its model, delete last, the end of a take, and the opening of the screens. Each one is answered, so no step and no busy
 * flag stays. The flow and the wiring are the real ones; the workers drop a block that throws, as in the app. No thread.
 */
class TrainingFlowBrokenCallTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val b by lazy { TrainingBrokenCallRig(tmp.root) }

    /** The page shows [failure] at idle, and the start control reaches the flow again. */
    private fun assertStartsAgain(what: String, failure: Int) {
        assertEquals("app: $what does not show its failure", failure, b.r.train().failure)
        assertEquals("app: $what did not end on idle", TrainingControl.STEP_IDLE, b.r.train().step)
        val pages: Int = b.r.control.trains.size
        b.flow.onAction(TrainingControl.ACTION_START)
        b.r.settle()
        assertTrue("app: start takes no tap after $what", b.r.control.trains.size > pages)
    }

    @Test
    fun `a start whose session throws ends the sending step`() {
        b.idlePage()
        b.accountBroken = true
        b.flow.onAction(TrainingControl.ACTION_START)
        b.r.settle()
        assertStartsAgain("a start whose session throws", TrainingControl.FAIL_TRY_LATER)
    }

    @Test
    fun `a start that the server worker refuses ends the sending step`() {
        b.idlePage()
        b.r.io.submitError = RuntimeException("the worker is closed")
        b.tap(TrainingControl.ACTION_START)
        b.r.settle()
        b.r.io.submitError = null
        assertStartsAgain("a start on a worker that refuses", TrainingControl.FAIL_TRY_LATER)
    }

    @Test
    fun `a check of the job whose session throws ends the checking step`() {
        b.finishedJob()
        b.flow.open()
        b.r.take.runAll()
        b.r.main.drain()
        b.accountBroken = true
        b.r.settle()
        assertStartsAgain("a check whose session throws", TrainingControl.FAIL_TRY_LATER)
    }

    @Test
    fun `a fetch of the model that throws ends the step`() {
        b.finishedJob()
        b.r.server.duringDownload = { error("the server port broke") }
        b.flow.open()
        b.r.settle()
        assertStartsAgain("a fetch that throws", TrainingControl.FAIL_TRY_LATER)
    }

    @Test
    fun `an install that throws ends the installing step`() {
        b.finishedJob()
        b.installBroken = true
        b.flow.open()
        repeat(PASSES) {
            b.r.take.runAll()
            b.drainMain()
            b.r.io.runAll()
        }
        assertStartsAgain("an install that throws", TrainingControl.FAIL_NOT_TURNED_ON)
    }

    @Test
    fun `delete last whose session throws tells that it failed and takes the next tap`() {
        b.r.seed(PhraseKind.WAKE, 2)
        b.flow.open()
        b.r.settle()
        b.accountBroken = true
        b.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        b.r.settle()
        assertEquals("app: the failed delete last is not told", TrainingControl.NOTE_DELETE_FAILED, b.r.record().note)
        b.accountBroken = false
        b.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        b.r.settle()
        assertEquals("app: delete last takes no tap after one that broke", TrainingControl.NOTE_DELETED, b.r.record().note)
    }

    @Test
    fun `a take whose end throws leaves the recording state of the page`() {
        b.flow.open()
        b.r.settle()
        b.flow.micTap()
        b.r.settle()
        assertTrue("app: the take did not start", b.r.record().recording)
        b.accountBroken = true
        b.flow.micStop()
        b.r.settle()
        assertFalse("app: the page shows a take that ended as running", b.r.record().recording)
        assertEquals("app: the lost take is not told", TrainingControl.NOTE_NOT_SAVED, b.r.record().note)
    }

    @Test
    fun `screens opened while the session throws draw the recording page`() {
        b.accountBroken = true
        b.flow.open()
        b.r.settle()
        assertEquals("app: the screens opened without a page", 1, b.r.control.records.size)
    }

    @Test
    fun `an install whose take state cannot be read is answered and touches nothing`() {
        var answer: UserModelInstallResult? = null
        val bridge = UserModelInstall(DroppingWorker(b.r.take), b.r.slot, {}, {}, { error("the take state cannot be read") })
        bridge.install(TrainedPhraseModel(PhraseKind.WAKE, PhraseModel(PhraseKind.WAKE, ByteArray(8) { 1 }, "0".repeat(64)), 15)) { answer = it }
        b.r.take.runAll()
        assertEquals("app: the install gave no answer", UserModelInstallResult.Failed(null), answer)
    }

    private companion object {
        /** Passes over the workers and the main queue, more than any call here needs. */
        const val PASSES: Int = 10
    }
}
