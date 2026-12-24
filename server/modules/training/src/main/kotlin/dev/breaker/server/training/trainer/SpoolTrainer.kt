package dev.breaker.server.training.trainer

import dev.breaker.shared.api.training.TrainingContract
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val CANCEL_ACK_NANOS = 5_000_000_000L
private const val CANCEL_ATTEMPTS = 2
private const val ALIVE_STALE_MILLIS = 30_000L
private const val SEEN_MARGIN_MILLIS = 5_000L
private const val STATUS_MAX_BYTES = 4_096L
private const val MAX_TIMEOUT_SECONDS = 86_400L

private val STATUS_STATE_FIRST = Regex(
    """\{\s*"state"\s*:\s*"(done|failed|timeout|cancelled)"\s*,\s*"exit"\s*:\s*(-?[0-9]{1,10})\s*\}""",
)
private val STATUS_EXIT_FIRST = Regex(
    """\{\s*"exit"\s*:\s*(-?[0-9]{1,10})\s*,\s*"state"\s*:\s*"(done|failed|timeout|cancelled)"\s*\}""",
)

/** What the runner's status file said, read strictly. */
private sealed interface Answer {
    /** No status yet. */
    object Pending : Answer

    /** Not one exact, well-formed status, or not a regular file where one must be. */
    object Refused : Answer

    /** The runner ended the job with this state and exit code. */
    class Ended(val state: String, val exit: Int) : Answer

    /** The open of the status did not finish in time. */
    object TimedOut : Answer
}

/** What one bounded read of a file in the output folder came back with. */
private sealed interface ReadResult {
    /** The bytes of a regular file, within the cap. */
    class Bytes(val bytes: ByteArray) : ReadResult

    /** A link, a folder, a file over the cap, or an attribute or read error: no bytes. */
    object Refused : ReadResult

    /** The open did not finish within the open timeout: the runner did not answer. */
    object TimedOut : ReadResult
}

/**
 * Runs the trainer in the trainer runner container, through two shared folders (the spool). The
 * service copies one job's input into a folder the runner can see, waits for the runner's status,
 * and copies the archive out. It never starts or kills a process: the runner does.
 *
 * Everything read from the output folder is untrusted. It is opened without following links, must
 * be a regular file, is size-capped, and the status must match one exact shape. A runner that does
 * not answer in time gives [TrainerOutcome.RUNNER_UNRESPONSIVE]. The archive still goes through the
 * worker's archive check.
 *
 * The job's folders are removed whatever happened, without following links.
 */
internal class SpoolTrainer(
    private val spoolIn: File,
    private val spoolOut: File,
    private val timeoutSeconds: Long,
    private val graceSeconds: Long = 60,
    private val pollMillis: Long = 1000,
    private val clock: () -> Long = { System.nanoTime() },
    private val ackWaitNanos: Long = CANCEL_ACK_NANOS,
    /** How long one read of the output folder may take to open; past it the read answers TimedOut. */
    private val openTimeoutMillis: Long = 5_000L,
    /** The attributes of a path, without following links. The type check before a read goes through it. */
    private val attributesOf: (Path) -> BasicFileAttributes = {
        Files.readAttributes(it, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    },
    /** The most regular files one job's input may hold. */
    private val maxInputFiles: Int = 2 * TrainingContract.MAX_SAMPLES_PER_KIND,
    /** The largest single file of one job's input, in bytes. */
    private val maxInputFileBytes: Long = TrainingContract.MAX_SAMPLE_BYTES.toLong(),
    /** The largest total of one job's input, in bytes. */
    private val maxInputBytes: Long = 2L * TrainingContract.MAX_SAMPLES_PER_KIND * TrainingContract.MAX_SAMPLE_BYTES.toLong(),
    /** How long after a job folder went a heartbeat must be dated to show that the runner saw it go. */
    private val seenMarginMillis: Long = SEEN_MARGIN_MILLIS,
) : Trainer {

    /** Set when the last run was cancelled and the runner missed the acknowledgement both times. */
    @Volatile
    private var unresponsive = false

    @Volatile
    private var unansweredAt: Long? = null

    /**
     * Where the reads of the output folder run. One at a time: a read blocked in the kernel holds the
     * slot, and later reads of this trainer queue behind it; see [readBounded].
     */
    private val readDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Detached from the caller: a read that outlives its timeout runs on here and its answer is dropped. */
    private val readScope = CoroutineScope(readDispatcher + SupervisorJob())

    override val unresponsiveAfterCancel: Boolean
        get() = unresponsive

    override val leftUnansweredAt: Long?
        get() = unansweredAt

    /**
     * The runner beats only while the folder of its job is there or its scratch is cleared, so a
     * heartbeat dated clearly after [removedAt] means no clip of that job is left. A heartbeat dated
     * ahead of the clock does not count.
     */
    override fun runnerHasSeen(removedAt: Long): Boolean {
        val alive = aliveMillis() ?: return false
        return alive > removedAt + seenMarginMillis && alive <= wallMillis()
    }

    init {
        require(timeoutSeconds in 1L..MAX_TIMEOUT_SECONDS) { "the spool timeout is out of range" }
        require(graceSeconds >= 0L) { "the spool grace is negative" }
        require(pollMillis > 0L) { "the spool poll interval is not positive" }
    }

    override suspend fun train(input: File, output: File): TrainerOutcome {
        unresponsive = false
        unansweredAt = null
        val refusal = withContext(Dispatchers.IO) { inputOutcome(input) }
        if (refusal != null) return refusal
        val id = UUID.randomUUID().toString().replace("-", "")
        val staging = File(spoolIn, ".$id.tmp")
        val jobIn = File(spoolIn, id)
        val jobOut = File(spoolOut, id)
        try {
            if (!publish(input, staging, jobIn)) return TrainerOutcome.FAILED
            return awaitOutcome(jobIn, jobOut, output)
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) {
                if (Files.exists(jobIn.toPath(), LinkOption.NOFOLLOW_LINKS) && !cancelAndAwait(jobIn, jobOut)) {
                    unresponsive = true
                }
            }
            throw cancellation
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                // jobIn is renamed out of view before its delete: a runner must never see a visible input folder
                // without job.json. Staging and jobOut keep the plain delete: staging is already a dot name, and
                // the output folder needs no hidden name, because the worker is its only reader.
                val unanswered = Files.exists(jobIn.toPath(), LinkOption.NOFOLLOW_LINKS) && !runnerAnswered(jobOut)
                deleteTree(staging)
                hideThenDelete(jobIn)
                // The runner makes the job's out folder before it copies a clip: without one, after the job folder
                // is hidden, it holds nothing of this job.
                if (unanswered && Files.exists(jobOut.toPath(), LinkOption.NOFOLLOW_LINKS)) unansweredAt = wallMillis()
                deleteTree(jobOut)
            }
        }
    }

    /**
     * Null when the input is within the caps. INPUT_REFUSED when the count, one file or the total is over
     * its cap; FAILED when the folder cannot be walked. Counts regular files only, without following
     * links, as [stage] copies them. Nothing is copied or created in the spool here.
     */
    private fun inputOutcome(input: File): TrainerOutcome? {
        var files = 0
        var total = 0L
        var over = false
        return try {
            Files.walkFileTree(
                input.toPath(),
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isRegularFile) {
                            files += 1
                            total += attrs.size()
                            if (files > maxInputFiles || attrs.size() > maxInputFileBytes || total > maxInputBytes) {
                                over = true
                                return FileVisitResult.TERMINATE
                            }
                        }
                        return FileVisitResult.CONTINUE
                    }
                },
            )
            if (over) TrainerOutcome.INPUT_REFUSED else null
        } catch (_: IOException) {
            TrainerOutcome.FAILED
        }
    }

    /** Stages the job under a hidden name and renames it into view. False when the disk refuses. */
    private suspend fun publish(input: File, staging: File, jobIn: File): Boolean =
        withContext(Dispatchers.IO) {
            try {
                stage(input, staging)
                Files.move(staging.toPath(), jobIn.toPath(), StandardCopyOption.ATOMIC_MOVE)
                true
            } catch (_: IOException) {
                false
            }
        }

    /** Copies the regular files of [input] into the staging folder, then writes job.json last. */
    private fun stage(input: File, staging: File) {
        val root = input.toPath()
        val dest = File(staging, "input").toPath()
        Files.createDirectories(dest)
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.createDirectories(dest.resolve(root.relativize(dir).toString()))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        Files.copy(file, dest.resolve(root.relativize(file).toString()))
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        Files.writeString(File(staging, "job.json").toPath(), "{\"version\":1,\"timeout_s\":$timeoutSeconds}")
    }

    /** Polls the job's status until it ends, the runner goes silent, or the time is up. */
    private suspend fun awaitOutcome(jobIn: File, jobOut: File, output: File): TrainerOutcome {
        val started = clock()
        val submittedAt = wallMillis()
        val limit = (timeoutSeconds + graceSeconds) * NANOS_PER_SECOND
        while (true) {
            val answer = withContext(Dispatchers.IO) { readStatus(jobOut) }
            if (answer is Answer.Ended) return finish(answer, jobOut, output)
            // Not cancelled: a status that cannot be opened in time returns at once, as a silent runner does.
            if (answer is Answer.TimedOut) return TrainerOutcome.RUNNER_UNRESPONSIVE
            if (answer is Answer.Refused) return TrainerOutcome.FAILED
            if (clock() - started > limit) {
                // A runner that still heartbeats is told to stop the job; a silent one is only reported.
                val silentNow = withContext(Dispatchers.IO) { silent(submittedAt) }
                if (!silentNow) {
                    withContext(NonCancellable) {
                        if (!cancelAndAwait(jobIn, jobOut)) {
                            unresponsive = true
                        }
                    }
                }
                return TrainerOutcome.RUNNER_UNRESPONSIVE
            }
            if (withContext(Dispatchers.IO) { silent(submittedAt) }) return TrainerOutcome.RUNNER_UNRESPONSIVE
            delay(pollMillis)
        }
    }

    private suspend fun readStatus(jobOut: File): Answer {
        val dir = jobOut.toPath()
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return Answer.Pending
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return Answer.Refused
        val status = dir.resolve("status")
        if (!Files.exists(status, LinkOption.NOFOLLOW_LINKS)) return Answer.Pending
        return when (val read = readBounded(status, STATUS_MAX_BYTES)) {
            is ReadResult.Bytes -> parseStatus(read.bytes)
            is ReadResult.Refused -> Answer.Refused
            is ReadResult.TimedOut -> Answer.TimedOut
        }
    }

    private fun parseStatus(bytes: ByteArray): Answer {
        val text = String(bytes, Charsets.UTF_8).trim()
        STATUS_STATE_FIRST.matchEntire(text)?.let { match ->
            return endedAnswer(match.groupValues[1], match.groupValues[2])
        }
        STATUS_EXIT_FIRST.matchEntire(text)?.let { match ->
            return endedAnswer(match.groupValues[2], match.groupValues[1])
        }
        return Answer.Refused
    }

    private fun endedAnswer(state: String, exitText: String): Answer {
        val exit = exitText.toIntOrNull() ?: return Answer.Refused
        return Answer.Ended(state, exit)
    }

    /**
     * Copies the archive out only for a done status with exit 0; anything else is a failure. An archive
     * whose open timed out means the runner did not answer, so that is RUNNER_UNRESPONSIVE.
     */
    private suspend fun finish(ended: Answer.Ended, jobOut: File, output: File): TrainerOutcome {
        if (ended.state != "done" || ended.exit != 0) return TrainerOutcome.FAILED
        val archive = when (val read = withContext(Dispatchers.IO) { readArchive(jobOut) }) {
            is ReadResult.Bytes -> read.bytes
            is ReadResult.Refused -> return TrainerOutcome.FAILED
            is ReadResult.TimedOut -> return TrainerOutcome.RUNNER_UNRESPONSIVE
        }
        return try {
            withContext(Dispatchers.IO) { output.writeBytes(archive) }
            TrainerOutcome.WROTE_ARCHIVE
        } catch (_: IOException) {
            TrainerOutcome.FAILED
        }
    }

    /** The archive's read result; an empty archive is Refused, as before. */
    private suspend fun readArchive(jobOut: File): ReadResult {
        val dir = jobOut.toPath()
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return ReadResult.Refused
        val read = readBounded(dir.resolve("model.tar.bz2"), TrainingContract.MAX_MODEL_BYTES.toLong())
        return if (read is ReadResult.Bytes && read.bytes.isEmpty()) ReadResult.Refused else read
    }

    /**
     * The bytes of a regular file, read without following a link and never more than [limit] bytes.
     * [ReadResult.Refused] for anything else: a link, a folder, a file over the cap, or an attribute or
     * read error. [ReadResult.TimedOut] when the open did not finish within [openTimeoutMillis].
     *
     * The type is checked first, through [attributesOf]. The open and the read then run in a detached
     * coroutine on [readDispatcher], and this function waits at most [openTimeoutMillis] for them. NIO
     * has no non-blocking open, so a FIFO swapped in after the check blocks the open in the kernel, and
     * no interrupt reaches it. After the timeout the caller gets TimedOut, but the blocked open keeps its
     * thread until the FIFO gets a writer, and the read slot stays taken meanwhile: later reads of this
     * trainer queue behind it and time out too. The primary defence is that the trainer uid cannot
     * write the output folder at all; the time bound is the second line.
     */
    private suspend fun readBounded(path: Path, limit: Long): ReadResult {
        val attrs = try {
            attributesOf(path)
        } catch (_: IOException) {
            return ReadResult.Refused
        }
        if (!attrs.isRegularFile || attrs.size() > limit) return ReadResult.Refused
        val read = readScope.async { readCapped(path, limit) }
        return withTimeoutOrNull(openTimeoutMillis) { read.await() } ?: ReadResult.TimedOut
    }

    /**
     * Opens without following links and reads at most [limit] bytes. Refused when there are more, or on a
     * read error.
     */
    private fun readCapped(path: Path, limit: Long): ReadResult =
        try {
            val bytes = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)
                .use { it.readNBytes((limit + 1).toInt()) }
            if (bytes.size <= limit) ReadResult.Bytes(bytes) else ReadResult.Refused
        } catch (_: IOException) {
            ReadResult.Refused
        }

    /**
     * Asks the runner to kill the job and waits for its acknowledgement. Each try deletes the cancel
     * file and creates it again, so a re-ask is a second creation the runner can see. Two tries at
     * most. Returns true when the ack came; false when both tries were missed. Runs in a
     * non-cancellable context.
     */
    private suspend fun cancelAndAwait(jobIn: File, jobOut: File): Boolean {
        repeat(CANCEL_ATTEMPTS) {
            withContext(Dispatchers.IO) { recreateCancel(File(jobIn, "cancel")) }
            if (awaitAck(jobOut)) return true
        }
        return false
    }

    private suspend fun awaitAck(jobOut: File): Boolean {
        val deadline = clock() + ackWaitNanos
        while (clock() < deadline) {
            if (withContext(Dispatchers.IO) { runnerAnswered(jobOut) }) return true
            delay(pollMillis)
        }
        return withContext(Dispatchers.IO) { runnerAnswered(jobOut) }
    }

    private fun recreateCancel(cancel: File) {
        try {
            Files.deleteIfExists(cancel.toPath())
            cancel.createNewFile()
        } catch (_: IOException) {
            // Best effort: the wait that follows reports whether the runner answered.
        }
    }

    /**
     * True when the runner has been silent for more than the stale limit since the job was sent.
     * The heartbeat is the mtime of the runner's `.alive` file; a missing or link heartbeat, or one
     * dated ahead of the decision clock, counts as silence from the moment of sending.
     */
    // spec: changed - clock seam: defaulted nowMillis threaded to the point of decision;
    // default path behaviour unchanged, no new public API (internal, same module).
    internal fun silent(submittedAt: Long, nowMillis: Long = wallMillis()): Boolean {
        val lastSeen = maxOf(submittedAt, aliveMillis()?.takeIf { it <= nowMillis } ?: submittedAt)
        return nowMillis - lastSeen > ALIVE_STALE_MILLIS
    }

    private fun aliveMillis(): Long? =
        try {
            val attrs = Files.readAttributes(
                File(spoolOut, ".alive").toPath(),
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
            if (attrs.isRegularFile) attrs.lastModifiedTime().toMillis() else null
        } catch (_: IOException) {
            null
        }

    private fun wallMillis(): Long = Clock.systemUTC().millis()

    /** Removes a job's folder without following links; see [deleteTreeNoFollow]. */
    private fun deleteTree(root: File) = deleteTreeNoFollow(root)
}

/**
 * True when the runner acknowledged the cancel, or the job already has a status regular file: the job
 * ended on its own before the cancel reached it, so there is nothing left to stop. Shared with the
 * start-up sweep, which waits on the same answer.
 */
internal fun runnerAnswered(jobOut: File): Boolean {
    val ack = File(jobOut, "cancel_ack").toPath()
    val status = File(jobOut, "status").toPath()
    return Files.isRegularFile(ack, LinkOption.NOFOLLOW_LINKS) ||
        Files.isRegularFile(status, LinkOption.NOFOLLOW_LINKS)
}
