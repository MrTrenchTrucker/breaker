package dev.breaker.server.training

import dev.breaker.server.training.config.TrainingConfig
import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.server.training.http.AccountEraser
import dev.breaker.server.training.http.HttpTokenCheck
import dev.breaker.server.training.http.RateLimits
import dev.breaker.server.training.http.TrainingApi
import dev.breaker.server.training.http.TrainingEngine
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.trainer.NoTrainer
import dev.breaker.server.training.trainer.SpoolTrainer
import dev.breaker.server.training.trainer.Trainer
import dev.breaker.server.training.trainer.sweepSpool
import dev.breaker.server.training.worker.TrainingWorker
import dev.breaker.server.training.worker.eraseEverything
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The trainer the configuration names: the runner through the spool folders, or none. */
internal fun trainerFor(config: TrainingConfig): Trainer =
    config.spoolIn?.let { spoolIn ->
        config.spoolOut?.let { spoolOut ->
            SpoolTrainer(File(spoolIn), File(spoolOut), config.trainerTimeoutSeconds.toLong())
        }
    } ?: NoTrainer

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
        AccountEraser(config.syncApiServiceKey) { accountId, gone -> eraseEverything(store, worker, accountId, gone) },
        worker::wake,
    )

/**
 * The start-up order: the interrupted jobs are ended, the spool is swept once, and only then the worker
 * starts, so the sweep is done before the worker's first claim. An exception from a step is not caught
 * here: it stops the start, and the later steps do not run.
 */
internal suspend fun runStartup(
    recover: suspend () -> Int,
    sweep: suspend () -> Unit,
    startWorker: () -> Unit,
) {
    recover()
    sweep()
    startWorker()
}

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
    val spoolIn = config.spoolIn
    val spoolOut = config.spoolOut
    val worker = TrainingWorker(store, trainerFor(config), workRoot)

    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    lateinit var workerJob: Job
    runBlocking {
        runStartup(
            recover = { store.recoverInterrupted() },
            sweep = {
                if (spoolIn != null && spoolOut != null) {
                    sweepSpool(File(spoolIn), File(spoolOut))
                }
            },
            startWorker = { workerJob = scope.launch { worker.run() } },
        )
    }
    val api = buildTrainingApi(store, worker, config)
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
