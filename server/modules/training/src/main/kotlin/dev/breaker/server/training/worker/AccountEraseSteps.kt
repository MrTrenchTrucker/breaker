package dev.breaker.server.training.worker

import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.store.eraseRows

/**
 * The whole erase of one account, in order: the rows (committed first), the running job, the job
 * folders, the write-ahead log. True only when nothing of the account is left; false means "ask
 * again" (the job has not stopped, a folder is still there, or the runner may still hold clips). Every call empties the log, also one that
 * finds no row. When a reader keeps it from being emptied, erased bytes are still in it: with [gone]
 * that is "ask again", because the caller repeats only a call that failed; without it the answer stands.
 */
internal suspend fun eraseEverything(store: TrainingStore, worker: TrainingWorker, accountId: Long, gone: Boolean): Boolean {
    val jobIds = store.eraseRows(accountId, gone)
    val stopped = worker.stopJobOf(accountId)
    val cleared = worker.clearWorkFolders(accountId, jobIds)
    val letGo = worker.runnerLetGo(accountId)
    val emptied = store.db.truncateLog()
    return stopped && cleared && letGo && (emptied || !gone)
}
