package dev.breaker.server.training.store

import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState
import dev.breaker.shared.api.TrainingKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingStoreTest {
    private val pair: Pair<TrainingStore, TrainingDatabase> = Fixtures.store()
    private val store: TrainingStore = pair.first
    private val alice = 11L
    private val bob = 22L

    @After
    fun close() = pair.second.close()

    private fun put(account: Long, kind: TrainingKind, id: String, bytes: ByteArray = Fixtures.wav()) =
        runBlocking { store.putSample(account, kind, id, bytes) }

    @Test
    fun a_repeat_of_a_sample_id_answers_the_same_receipt_and_keeps_one_sample() {
        val first = put(alice, TrainingKind.WAKE, "s1", Fixtures.wav(100)) as PutSample.Stored
        val again = put(alice, TrainingKind.WAKE, "s1", Fixtures.wav(200)) as PutSample.Stored
        assertEquals("the repeat must answer the first receipt", first.receipt, again.receipt)
        assertEquals(1, again.receipt.count)
    }

    @Test
    fun the_twenty_first_distinct_sample_of_a_kind_is_refused_and_the_other_kind_is_not() {
        for (i in 1..20) assertTrue(put(alice, TrainingKind.WAKE, "w$i") is PutSample.Stored)
        assertEquals("a 21st wake sample must be refused", PutSample.Full, put(alice, TrainingKind.WAKE, "w21"))
        assertTrue("a repeat of a stored id is still 200 when full", put(alice, TrainingKind.WAKE, "w5") is PutSample.Stored)
        assertTrue("send has its own 20", put(alice, TrainingKind.SEND, "x1") is PutSample.Stored)
    }

    @Test
    fun one_account_never_sees_another_accounts_samples_jobs_or_model() = runBlocking {
        for (i in 1..20) put(alice, TrainingKind.WAKE, "w$i")
        val bobFirst = put(bob, TrainingKind.WAKE, "w1") as PutSample.Stored
        assertEquals("bob's count must not include alice's samples", 1, bobFirst.receipt.count)
        val job = store.startJob(alice).status.jobId
        assertNull("bob must not read alice's job", store.jobStatus(bob, job))
        assertEquals("bob must not reach alice's model", ModelLookup.NotFound, store.model(bob, job))
        store.deleteSamples(bob)
        assertEquals("bob's delete must leave alice's samples", 20, store.samplesFor(alice, 0)!!.size)
    }

    @Test
    fun start_answers_the_active_job_then_a_new_job_after_it_finished() = runBlocking {
        val first = store.startJob(alice)
        assertTrue(first is StartJob.Created)
        val again = store.startJob(alice)
        assertTrue("a second start while queued must answer the same job", again is StartJob.Existing)
        assertEquals(first.status.jobId, again.status.jobId)
        val claimed = store.claimNext()!!
        assertEquals(TrainingJobState.RUNNING, (store.startJob(alice) as StartJob.Existing).status.state)
        store.finishFailed(claimed, TrainingJobFailure.TRAINING_ERROR)
        val retrain = store.startJob(alice)
        assertTrue("a start after a finished job is a retrain", retrain is StartJob.Created)
        assertTrue(retrain.status.jobId != first.status.jobId)
    }

    @Test
    fun the_queue_is_first_in_first_out_across_accounts_and_runs_one_job_at_a_time() = runBlocking {
        val a = store.startJob(alice).status.jobId
        val b = store.startJob(bob).status.jobId
        val first = store.claimNext()!!
        assertEquals("the oldest job runs first", a, first.jobId)
        assertNull("no second job while one is running", store.claimNext())
        store.finishFailed(first, TrainingJobFailure.TRAINING_ERROR)
        assertEquals(b, store.claimNext()!!.jobId)
    }

    @Test
    fun deleting_samples_fails_a_queued_job_and_a_running_job_never_ends_done() = runBlocking {
        put(alice, TrainingKind.WAKE, "w1")
        val queued = store.startJob(alice).status.jobId
        store.deleteSamples(alice)
        val status = store.jobStatus(alice, queued)!!
        assertEquals("a queued job must fail when its samples are deleted", TrainingJobState.FAILED, status.state)
        assertEquals(TrainingJobFailure.TOO_FEW_SAMPLES, status.failure)

        val running = store.startJob(alice).status.jobId
        val claimed = store.claimNext()!!
        assertEquals(running, claimed.jobId)
        store.deleteSamples(alice)
        assertNull("the samples of the old generation are gone", store.samplesFor(alice, claimed.generation))
        val stored = store.finishDone(claimed, Fixtures.archive(), "ab".repeat(32), 20)
        assertFalse("a job whose samples were deleted must not end done", stored)
        assertEquals(TrainingJobFailure.TOO_FEW_SAMPLES, store.jobStatus(alice, running)!!.failure)
        assertEquals("no model may be stored: a failed job has none", ModelLookup.NotDone, store.model(alice, running))
    }

    @Test
    fun a_done_job_serves_its_model_until_the_model_is_deleted() = runBlocking {
        val job = store.startJob(alice).status.jobId
        assertEquals(ModelLookup.NotDone, store.model(alice, job))
        val claimed = store.claimNext()!!
        assertEquals("a running job's model is not done", ModelLookup.NotDone, store.model(alice, job))
        val archive = Fixtures.archive()
        assertTrue(store.finishDone(claimed, archive, "cd".repeat(32), 21))
        val found = store.model(alice, job) as ModelLookup.Found
        assertTrue(found.bytes.contentEquals(archive))
        assertEquals(archive.size, found.sizeBytes)
        assertEquals(21, found.samplesUsed)
        store.deleteModel(alice)
        assertEquals("a deleted model answers not found", ModelLookup.NotFound, store.model(alice, job))
        assertEquals(TrainingJobState.DONE, store.jobStatus(alice, job)!!.state)
    }

    @Test
    fun a_job_left_running_by_a_stopped_process_ends_as_training_error() = runBlocking {
        val job = store.startJob(alice).status.jobId
        store.claimNext()
        assertEquals(1, store.recoverInterrupted())
        val status = store.jobStatus(alice, job)!!
        assertEquals(TrainingJobState.FAILED, status.state)
        assertEquals(TrainingJobFailure.TRAINING_ERROR, status.failure)
    }

    @Test
    fun random_job_ids_follow_the_contract_pattern() {
        repeat(50) { assertTrue(Regex("^[A-Za-z0-9_-]{1,64}$").matches(randomJobId())) }
    }
}
