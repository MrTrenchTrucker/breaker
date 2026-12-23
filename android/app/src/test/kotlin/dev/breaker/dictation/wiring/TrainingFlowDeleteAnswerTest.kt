package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the page says after a delete that broke, on workers that drop a block that throws, as in the app. The line is true
 * (the server delete is owed, or the phone's part failed), it stands on the page also while the counts cannot be read, the
 * screens that joined are told, and train again can be tapped. The flow and the wiring are the real ones; no thread.
 */
class TrainingFlowDeleteAnswerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The two confirmed calls that ask the server. */
    private val serverDeletes: List<String> = listOf(TrainingControl.ACTION_AGAIN_YES, TrainingControl.ACTION_EVERYTHING_YES)

    private fun idlePage(): TrainingBrokenCallRig = TrainingBrokenCallRig(tmp.newFolder()).idlePage()

    private fun assertShown(b: TrainingBrokenCallRig, what: String, failure: Int) {
        assertEquals("app: $what does not show its failure", failure, b.r.train().failure)
        assertEquals("app: $what did not end on idle", TrainingControl.STEP_IDLE, b.r.train().step)
    }

    /** Train again opens its question in [flow], and its yes runs a clean delete to the recording page. */
    private fun assertTakesTaps(b: TrainingBrokenCallRig, what: String, flow: TrainingFlow = b.flow) {
        flow.onAction(TrainingControl.ACTION_AGAIN)
        b.r.settle()
        assertEquals("app: train again takes no tap after $what", TrainingControl.CONFIRM_AGAIN, b.r.train().confirm)
        val pages: Int = b.r.control.records.size
        flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        b.r.settle()
        assertTrue("app: a second delete after $what did not open the recording page", b.r.control.records.size > pages)
    }

    @Test
    fun `a server that throws after the phone part tells that the server delete is owed`() {
        for (yes in serverDeletes) {
            val b = idlePage()
            b.r.server.duringDeleteSamples = { error("the server port broke") }
            b.tap(yes)
            b.r.settle()
            b.r.server.duringDeleteSamples = null
            assertShown(b, "$yes with a server that throws", TrainingControl.FAIL_DELETE_PENDING)
            assertTakesTaps(b, "$yes with a server that throws")
        }
    }

    @Test
    fun `a throw while a recording is left on the phone does not say that the recordings are removed`() {
        for (yes in serverDeletes) {
            val b = idlePage()
            b.r.server.duringDeleteSamples = {
                b.r.seed(PhraseKind.WAKE, 1)
                error("the server port broke")
            }
            b.tap(yes)
            b.r.settle()
            assertShown(b, "$yes with a recording left", TrainingControl.FAIL_THIS_PHONE)
        }
    }

    @Test
    fun `the failure stands on the page while the session throws on every read`() {
        for (yes in serverDeletes) {
            val b = idlePage()
            b.accountBroken = true
            b.tap(yes)
            b.r.settle()
            assertShown(b, "$yes with a session that throws", TrainingControl.FAIL_THIS_PHONE)
            assertEquals("app: $yes asked the server without a session", emptyList<String>(), b.r.server.calls)
            b.accountBroken = false
            assertTakesTaps(b, "$yes with a session that throws")
        }
    }

    @Test
    fun `the failure stands on the page while the take worker refuses every block`() {
        for (yes in serverDeletes + TrainingControl.ACTION_STANDARD_YES) {
            val b = idlePage()
            b.r.take.submitError = RuntimeException("the worker is closed")
            b.tap(yes)
            b.drainMain()
            assertShown(b, "$yes on a worker that refuses", TrainingControl.FAIL_THIS_PHONE)
            b.r.take.submitError = null
            assertTakesTaps(b, "$yes on a worker that refuses")
        }
    }

    @Test
    fun `screens built again after a broken delete take taps`() {
        for (yes in serverDeletes) {
            val b = idlePage()
            b.r.server.duringDeleteSamples = { error("the server port broke") }
            b.tap(yes)
            b.r.settle()
            b.r.server.duringDeleteSamples = null
            val again: TrainingFlow = b.newFlow()
            again.open()
            b.r.settle()
            again.onAction(TrainingControl.ACTION_NEXT)
            again.onAction(TrainingControl.ACTION_NEXT)
            b.r.settle()
            assertTakesTaps(b, "$yes in new screens", again)
        }
    }

    @Test
    fun `screens that joined a delete that breaks are told its failure once`() {
        val b = idlePage()
        b.r.server.duringDeleteSamples = { error("the server port broke") }
        b.tap(TrainingControl.ACTION_EVERYTHING_YES)
        b.r.take.runAll()
        b.r.main.drain()
        b.newFlow().open()
        b.r.main.drain()
        val before: Int = b.r.control.trains.size
        b.r.settle()
        val told: Int = b.r.control.trains.drop(before).count { it.failure == TrainingControl.FAIL_DELETE_PENDING }
        assertEquals("app: the two screens did not each show the failure once", 2, told)
    }
}
