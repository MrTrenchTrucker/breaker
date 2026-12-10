package dev.breaker.server.training.worker

import dev.breaker.server.training.store.ClaimedJob
import dev.breaker.server.training.store.StoredSample
import dev.breaker.shared.api.TrainingJobFailure

/**
 * The store calls the training worker makes. The store implements it; a test can implement it with a
 * fake, because the store class itself is final.
 */
internal interface WorkerStore {
    suspend fun claimNext(): ClaimedJob?

    suspend fun samplesFor(accountId: Long, generation: Long): List<StoredSample>?

    suspend fun finishFailed(job: ClaimedJob, failure: TrainingJobFailure)

    suspend fun finishDone(job: ClaimedJob, archive: ByteArray, sha256: String, samplesUsed: Int): Boolean
}
