package dev.breaker.server.training.trainer

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.delay

private const val NANOS_PER_MILLI = 1_000_000L

/** The name SpoolTrainer gives a job: 32 lower-case hex digits. */
private val JOB = Regex("[0-9a-f]{32}")

/**
 * The hidden names of the spool: the staging folder SpoolTrainer gives a job before it renames the folder
 * into view (`.<32hex>.tmp`), and the name a job folder is moved to before its delete ([hideThenDelete],
 * `.gone-<32hex>.tmp`). Both are dot names, which the runner ignores.
 */
private val STAGING = Regex("\\.(?:gone-)?[0-9a-f]{32}\\.tmp")

/**
 * The start-up sweep of the spool. It runs once, before the worker starts, when no job of this
 * service can be live. Hidden staging and leftover names are removed from both folders. Each job folder
 * left in the input is asked to stop (a cancel file), the runner gets [ackWaitMillis] to answer with an
 * acknowledgement or a status, and then both of the job's folders are removed. Output folders with no
 * input folder are removed. Links, regular files and any other name are left alone.
 */
internal suspend fun sweepSpool(
    spoolIn: File,
    spoolOut: File,
    ackWaitMillis: Long = 10_000L,
    pollMillis: Long = 250L,
) {
    for (folder in listOf(spoolIn, spoolOut)) {
        for (entry in folder.listFiles().orEmpty()) {
            if (STAGING.matches(entry.name) && isRealDirectory(entry.toPath())) {
                deleteTreeNoFollow(entry)
            }
        }
    }
    for (entry in spoolIn.listFiles().orEmpty()) {
        if (!JOB.matches(entry.name) || !isRealDirectory(entry.toPath())) continue
        createCancel(File(entry, "cancel"))
        waitForAnswer(File(spoolOut, entry.name), ackWaitMillis, pollMillis)
        hideThenDelete(entry)
        deleteTreeNoFollow(File(spoolOut, entry.name))
    }
    for (entry in spoolOut.listFiles().orEmpty()) {
        if (!JOB.matches(entry.name) || !isRealDirectory(entry.toPath())) continue
        if (!Files.exists(File(spoolIn, entry.name).toPath(), LinkOption.NOFOLLOW_LINKS)) {
            deleteTreeNoFollow(entry)
        }
    }
}

private fun isRealDirectory(path: Path): Boolean = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)

private fun createCancel(cancel: File) {
    try {
        cancel.createNewFile()
    } catch (_: IOException) {
        // Best effort: the wait that follows reports whether the runner answered.
    }
}

/** Polls for the runner's answer until it comes or [ackWaitMillis] has passed. */
private suspend fun waitForAnswer(jobOut: File, ackWaitMillis: Long, pollMillis: Long) {
    val deadline = System.nanoTime() + ackWaitMillis * NANOS_PER_MILLI
    while (!runnerAnswered(jobOut) && System.nanoTime() < deadline) {
        delay(pollMillis)
    }
}

/** Removes a tree without following links: a link is deleted, never its target. Best effort. */
internal fun deleteTreeNoFollow(root: File) {
    val path = root.toPath()
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
    try {
        Files.walkFileTree(
            path,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    } catch (_: IOException) {
        // A folder that cannot be removed does not change the outcome of the run.
    }
}

/**
 * Removes a job folder so that its visible name goes first: the folder is renamed to a hidden name in
 * the same parent, and [deleteFn] deletes that name. So no visible folder is ever left holding part of a
 * job. If the rename fails, [deleteFn] deletes the folder under its own name, so it is never left behind.
 * Nothing is deleted when the name is absent.
 */
internal fun hideThenDelete(
    root: File,
    moveFn: (Path, Path) -> Unit = { source, target -> Files.move(source, target, StandardCopyOption.ATOMIC_MOVE) },
    deleteFn: (File) -> Unit = ::deleteTreeNoFollow,
) {
    if (!Files.exists(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return
    val hidden = File(root.parentFile, ".gone-" + UUID.randomUUID().toString().replace("-", "") + ".tmp")
    val moved = try {
        moveFn(root.toPath(), hidden.toPath())
        true
    } catch (_: IOException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    }
    deleteFn(if (moved) hidden else root)
}
