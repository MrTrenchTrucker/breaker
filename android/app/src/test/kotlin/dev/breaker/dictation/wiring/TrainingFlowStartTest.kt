package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.TrainingLimits
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Train my voice action of the training flow over the fakes of [TrainingFlowRig], one test per answer of the start that the
 * flow can reach with a real store and a real client: the uploading step first, then the step and the failure of each
 * answer. The store and the client are the real ones; only the server answers are scripted. The answer StoreFailed needs
 * an unreadable ledger, which this rig does not make, so it is not reached here; its row is in TrainingOutcomesTest.
 */
class TrainingFlowStartTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** A rig on the training page with [wake] wake and [send] send recordings stored, samples of [wavBytes] bytes. */
    private fun trainingPage(wake: Int = 10, send: Int = 10, wavBytes: Int = 3): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.root, wavBytes)
        r.seed(PhraseKind.WAKE, wake)
        r.seed(PhraseKind.SEND, send)
        r.toTrainingPage()
        return r
    }

    /** Taps Train my voice and lets every worker finish. */
    private fun start(r: TrainingFlowRig): TrainingFlowRig {
        r.flow.onAction(TrainingControl.ACTION_START)
        r.settle()
        return r
    }

    @Test
    fun `start shows the uploading step before the server is called, then the queued step once the job starts`() {
        val r = trainingPage()
        r.flow.onAction(TrainingControl.ACTION_START)
        r.main.drain()
        assertEquals("app: the uploading step did not show first", TrainingControl.STEP_UPLOADING, r.train().step)
        assertEquals("app: the server was called before the uploading step showed", emptyList<String>(), r.server.calls)
        assertEquals("app: the upload was not put on the server worker", 1, r.io.pending)
        r.settle()
        assertEquals("app: the job did not show queued", TrainingControl.STEP_QUEUED, r.train().step)
        assertEquals("app: the queued job shows a failure", TrainingControl.FAIL_NONE, r.train().failure)
        assertEquals("app: the samples were not uploaded, one call each", 20, r.server.calls.count { it == "upload" })
        assertEquals("app: the job was not started last", "start", r.server.calls.last())
    }

    @Test
    fun `start with fewer than the minimum of one phrase uploads nothing and shows the needs more failure`() {
        val r = start(trainingPage(wake = 9, send = 10))
        assertEquals("app: a short phrase did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: a short phrase did not show needs more", TrainingControl.FAIL_NEEDS_MORE, r.train().failure)
        assertEquals("app: samples were uploaded for a short phrase", emptyList<String>(), r.server.calls)
    }

    @Test
    fun `start with a sample over the upload limit shows the phone failure and uploads nothing`() {
        val r = start(trainingPage(wavBytes = TrainingLimits.MAX_UPLOAD_BYTES + 1))
        assertEquals("app: a too large sample did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: a too large sample did not show this phone", TrainingControl.FAIL_THIS_PHONE, r.train().failure)
        assertEquals("app: a too large sample was uploaded", emptyList<String>(), r.server.calls)
    }

    @Test
    fun `an upload that fails with no reply shows try later and stops at the first sample`() {
        val r = trainingPage()
        r.server.upload = TrainingResult.Network
        start(r)
        assertEquals("app: a failed upload did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: a failed upload did not show try later", TrainingControl.FAIL_TRY_LATER, r.train().failure)
        assertEquals("app: the run went on after the first failed upload", 1, r.server.calls.count { it == "upload" })
    }

    @Test
    fun `an upload refused for the session shows not signed in`() {
        val r = trainingPage()
        r.server.upload = TrainingResult.NotSignedIn
        start(r)
        assertEquals("app: a refused session did not show not signed in", TrainingControl.FAIL_NOT_SIGNED_IN, r.train().failure)
        assertEquals("app: a refused session did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `an upload with no server configured shows no server`() {
        val r = trainingPage()
        r.server.upload = TrainingResult.NoServer
        start(r)
        assertEquals("app: no server did not show no server", TrainingControl.FAIL_NO_SERVER, r.train().failure)
    }

    @Test
    fun `a job that does not start after the uploads shows try later`() {
        val r = trainingPage()
        r.server.start = TrainingResult.Network
        start(r)
        assertEquals("app: a job that did not start did not show try later", TrainingControl.FAIL_TRY_LATER, r.train().failure)
        assertEquals("app: the uploads did not all run before the job start", 20, r.server.calls.count { it == "upload" })
    }

    @Test
    fun `a started job whose id cannot be saved shows this phone`() {
        val r = trainingPage()
        r.server.start = TrainingResult.Ok(dev.breaker.dictation.training.client.JobId("j".repeat(MAX_JOB_LENGTH_PLUS_ONE)))
        start(r)
        assertEquals("app: a job id that cannot be saved did not show this phone", TrainingControl.FAIL_THIS_PHONE, r.train().failure)
        assertEquals("app: a job id that cannot be saved did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `an owed server delete is retried first and while it fails nothing is uploaded`() {
        val r = trainingPage()
        assertTrue("app: the owed delete was not marked", checkNotNull(r.wiring.session()).store.setServerDeletePending(true) is dev.breaker.dictation.training.client.StoreResult.Ok<*>)
        r.server.deleteSamples = TrainingResult.Refused
        start(r)
        assertEquals("app: an owed delete did not show delete pending", TrainingControl.FAIL_DELETE_PENDING, r.train().failure)
        assertEquals("app: an owed delete did not stop the run first", listOf("delete samples", "delete model"), r.server.calls)
    }

    @Test
    fun `start with nobody signed in shows not signed in and calls no server`() {
        val r = trainingPage()
        r.signedIn = false
        start(r)
        assertEquals("app: a start with nobody signed in did not show not signed in", TrainingControl.FAIL_NOT_SIGNED_IN, r.train().failure)
        assertEquals("app: a start with nobody signed in did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: a start with nobody signed in called the server", emptyList<String>(), r.server.calls)
    }

    private companion object {
        /** One more than the job id length the store accepts; a job id this long cannot be saved. */
        const val MAX_JOB_LENGTH_PLUS_ONE: Int = 129
    }
}
