package dev.breaker.server.training.worker

import dev.breaker.server.training.trainer.deleteTreeNoFollow
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The shape of a job id the store makes, and so of a job's folder under the work root. */
private val JOB_FOLDER = Regex("job-[0-9a-f]{16}")

/** Removes [folder] without following links. True when nothing is left under its name. */
internal fun removeWorkFolder(folder: File): Boolean {
    deleteTreeNoFollow(folder)
    return !Files.exists(folder.toPath(), LinkOption.NOFOLLOW_LINKS)
}

/**
 * Clears the job folders a stopped process left under [root], with their clips. Only real folders
 * directly under the root whose name has the shape of a job id; links and other names stay.
 */
internal fun sweepWorkRoot(root: File) {
    for (entry in root.listFiles().orEmpty()) {
        if (JOB_FOLDER.matches(entry.name) && Files.isDirectory(entry.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            removeWorkFolder(entry)
        }
    }
}
