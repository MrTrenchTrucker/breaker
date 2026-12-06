package dev.breaker.server.training.trainer

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a trainer run answered. */
internal enum class TrainerOutcome {
    /** The trainer exited 0 and wrote the output file. The archive is still checked after this. */
    WROTE_ARCHIVE,

    /** Any other end: a non-zero exit, no output, a timeout, or a trainer that could not start. */
    FAILED,
}

/**
 * The trainer port (ADR-057, proposed). [input] holds `wake/` and `send/`, each with the usable
 * 16 kHz mono WAV clips of one phrase; the trainer writes the model archive (tar.bz2, the phone's
 * user keyword layout) to [output].
 */
internal interface Trainer {
    suspend fun train(input: File, output: File): TrainerOutcome
}

/** No trainer configured: every run fails, so a job with enough samples ends as training_error. */
internal object NoTrainer : Trainer {
    override suspend fun train(input: File, output: File): TrainerOutcome = TrainerOutcome.FAILED
}

/**
 * Runs the trainer as a child process: `[command] <input> <output>`. Its standard output and error
 * are discarded, so nothing the trainer prints (paths, sample names) reaches this service's log.
 * The run is bounded by [timeoutSeconds]; on the timeout, or when the calling coroutine is
 * cancelled, the process is killed and waited for.
 *
 * The child does not inherit this service's environment: it gets only [childEnvironment] of
 * [parentEnvironment], so the sync-api service key and the service's own settings never reach
 * the trainer or anything it loads.
 */
internal class ProcessTrainer(
    private val command: String,
    private val timeoutSeconds: Long,
    private val parentEnvironment: Map<String, String> = System.getenv(),
) : Trainer {

    override suspend fun train(input: File, output: File): TrainerOutcome {
        val process = try {
            withContext(Dispatchers.IO) {
                val builder = ProcessBuilder(command, input.absolutePath, output.absolutePath)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                builder.environment().clear()
                builder.environment().putAll(childEnvironment(parentEnvironment))
                builder.start()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return TrainerOutcome.FAILED
        }
        try {
            val exited = withTimeoutOrNull(TimeUnit.SECONDS.toMillis(timeoutSeconds)) { process.onExit().await() }
            if (exited == null) {
                kill(process)
                return TrainerOutcome.FAILED
            }
            val wrote = withContext(Dispatchers.IO) { output.isFile && output.length() > 0 }
            return if (process.exitValue() == 0 && wrote) TrainerOutcome.WROTE_ARCHIVE else TrainerOutcome.FAILED
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) { kill(process) }
            throw cancellation
        }
    }

    private suspend fun kill(process: Process) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly()
        process.onExit().await()
    }
}

/** The variables a trainer may see: a few basics and its own `BREAKER_TRAINER_*` settings. */
internal fun childEnvironment(parent: Map<String, String>): Map<String, String> =
    parent.filterKeys { it in TRAINER_BASICS || it.startsWith(TRAINER_PREFIX) }

private val TRAINER_BASICS = setOf("PATH", "HOME", "LANG", "LC_ALL", "TZ", "TMPDIR")
private const val TRAINER_PREFIX = "BREAKER_TRAINER_"
