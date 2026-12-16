package dev.breaker.dictation.wiring

import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The account check before the install (item 4): a model fetched for an account that signs out during the download
 * is not installed, and the same fetch for the account still signed in is installed. Real files in a temporary
 * folder; no thread.
 */
class TrainingFlowInstallAccountTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    @Test
    fun `a model fetched for an account that is not signed in is not installed`() {
        val r = rig()
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.server.duringDownload = { r.signedIn = false }
        r.flow.open()
        r.settle()
        assertTrue("app: a model fetched for an account that is not signed in must not be installed", r.installed.isEmpty())
        assertEquals("app: the page is idle after the account mismatch", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: no failure is shown after the account mismatch", TrainingControl.FAIL_NONE, r.train().failure)
    }

    @Test
    fun `a model fetched for the signed-in account is installed`() {
        val r = rig()
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.flow.open()
        r.settle()
        assertEquals("app: the model fetched for the signed-in account is installed", 1, r.installed.size)
        assertEquals("app: the page shows installed after the install", TrainingControl.STEP_INSTALLED, r.train().step)
    }
}
