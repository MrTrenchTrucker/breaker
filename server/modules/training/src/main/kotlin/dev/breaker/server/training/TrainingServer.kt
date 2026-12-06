package dev.breaker.server.training

import dev.breaker.server.training.config.TrainingConfig
import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.server.training.http.HttpTokenCheck
import dev.breaker.server.training.http.RateLimits
import dev.breaker.server.training.http.TrainingApi
import dev.breaker.server.training.http.TrainingEngine
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.trainer.NoTrainer
import dev.breaker.server.training.trainer.ProcessTrainer
import dev.breaker.server.training.trainer.Trainer
import dev.breaker.server.training.worker.TrainingWorker
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The trainer the configuration names: the child process, or none. */
internal fun trainerFor(config: TrainingConfig): Trainer =
    config.trainerCommand?.let { ProcessTrainer(it, config.trainerTimeoutSeconds.toLong()) } ?: NoTrainer

/** The limits the configuration asks for: the defaults when on, none when off. */
internal fun limitsFor(config: TrainingConfig, clock: Clock = Clock.systemUTC()): RateLimits? =
    if (config.rateLimitsOn) RateLimits(clock) else null

/**
 * Builds the api, the store's worker and the token check from the configuration. The one place
 * main() and a test wire the service, so a wiring mistake cannot hide.
 */
internal fun buildTrainingApi(store: TrainingStore, worker: TrainingWorker, config: TrainingConfig): TrainingApi =
    TrainingApi(
        store,
        HttpTokenCheck(config.syncApiBaseUrl, config.syncApiServiceKey),
        limitsFor(config),
        worker::wake,
    )

/**
 * The entry point. Reads the configuration (refusing to start on a missing or bad value), opens
 * the database, ends any job a stopped process left running as training_error, starts the
 * worker and the HTTP engine, and on shutdown stops the engine, cancels the worker and closes
 * the database.
 */
fun main() {
    val config = TrainingConfig.fromEnv()
    val workRoot = File(config.workDir)
    check(workRoot.isDirectory || workRoot.mkdirs()) { "training: the work folder cannot be made" }
    val db = TrainingDatabase.open(config.databasePath)
    val store = TrainingStore(db)
    runBlocking { store.recoverInterrupted() }
    val worker = TrainingWorker(store, trainerFor(config), workRoot)
    val api = buildTrainingApi(store, worker, config)

    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val workerJob = scope.launch { worker.run() }
    var stopServer: () -> Unit = {}
    val server = TrainingEngine.start(api, config.bindAddress, config.port) {
        stopServer()
        scope.cancel()
        try {
            withTimeout(5_000) { workerJob.join() }
            db.close()
        } catch (_: TimeoutCancellationException) {
            // The worker did not stop in time; leave the database to the process exit. The job
            // stays running and the next start ends it as training_error.
        }
    }
    stopServer = { server.stop(1000, 5000) }
    runBlocking { workerJob.join() }
}
