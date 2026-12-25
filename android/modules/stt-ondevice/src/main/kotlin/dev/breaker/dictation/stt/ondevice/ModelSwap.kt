package dev.breaker.dictation.stt.ondevice

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Puts a new copy of a model in the place of the installed one, and puts things right after a stop in between.
 *
 * A new copy is built whole in `<id>.next` in staging. Two renames swap it in: the installed folder goes aside to
 * `<id>.old`, then `<id>.next` takes its place. A process that ends between the two leaves no installed folder, and
 * [heal] finishes the swap. Nothing is deleted here unless it was seen to be bad or spare: a look that failed
 * ([Look.NotKnown]) leaves everything where it is, and the next call looks again.
 *
 * Loads run while an install runs. Every step that touches an installed folder holds one lock for the models folder,
 * the same one for every store object on that folder. It covers renames, deletes and the write of a stamp, never a
 * download, an unpack or a hash. [swaps] lets a load notice that another copy took the place of the one it judges.
 */
internal class ModelSwap(
    private val root: File,
    private val staging: File,
    private val remove: (File) -> Boolean,
    private val discard: (File) -> Boolean,
    private val rename: (File, File) -> Boolean,
    private val looks: FileLook,
) {
    private val folder = folderOf(root)

    /** The folder a new copy of [id] is built in. */
    fun next(id: String): File = File(staging, id + NEXT_SUFFIX)

    /** The folder the earlier copy of [id] waits in until the new one is in its place. */
    fun old(id: String): File = File(staging, id + OLD_SUFFIX)

    /** The archive an earlier version of the app moved aside before it installed a new one. */
    fun backup(id: String): File = File(staging, id + LocalModelStore.BACKUP_SUFFIX)

    /** How often the installed copy of [id] was replaced since the process started. */
    fun swaps(id: String): Int = synchronized(folder) { folder.swaps[id] ?: 0 }

    /** Runs [action] while no copy can be swapped, and only when [seen] is still the count of [id]; else null. */
    fun <T> ifSame(id: String, seen: Int, action: () -> T): T? =
        synchronized(folder) { if (swaps(id) == seen) action() else null }

    /**
     * Brings the best copy of [id] home from staging when none is installed. True means that one is installed now, false
     * that there is none anywhere. Null means that it is not known now: a look failed, or the copy that waits cannot be
     * moved. Nothing was deleted then.
     */
    fun heal(id: String): Boolean? {
        if (looks.at(archiveOf(home(id))).isFilled == true) return true
        return synchronized(folder) {
            val installed = looks.at(archiveOf(home(id))).isFilled
            if (installed == false) bringHome(id) else installed
        }
    }

    /**
     * What an install of [id] does first: [heal], then clear what earlier installs left in staging, so the free-space
     * check sees that room. All of it is spare then, because a model is installed or no copy holds one. False means that
     * [heal] could not tell, and nothing is deleted.
     */
    fun prepare(id: String): Boolean {
        synchronized(folder) {
            if (heal(id) == null) return false
            if (backup(id).exists()) discard(backup(id))
            for (left in listOf(next(id), old(id), File(staging, id + LocalModelStore.EXTRACTING_SUFFIX))) {
                if (left.exists()) remove(left)
            }
            return true
        }
    }

    /**
     * Swaps the finished `<id>.next`, whose archive has [digest], in. When the second rename fails the earlier copy
     * is put back. True means the new copy is installed; the earlier one then waits for [dropOld]. Only a copy that was
     * seen to be whole is swapped in, because the earlier one is deleted for it: a delete can run into the unpack.
     */
    fun swapIn(id: String, digest: String): Boolean {
        synchronized(folder) {
            val home = home(id)
            // A load that found no installed copy has already brought the new one home.
            if (looks.at(next(id)) is Look.NotThere) return UnpackedStamp.read(filesOf(home))?.archiveDigest == digest
            if (worthOf(next(id)) != Worth.WHOLE) return false
            val aside = looks.at(home) !is Look.NotThere
            if (aside && !move(id, home, old(id))) return false
            if (move(id, next(id), home)) return true
            if (aside) move(id, old(id), home)
            return false
        }
    }

    /** Deletes the earlier copy after a swap. A failed delete costs room until the next install of [id]. */
    fun dropOld(id: String) {
        synchronized(folder) { if (old(id).exists() && looks.at(archiveOf(home(id))).isFilled == true) remove(old(id)) }
    }

    /**
     * Deletes the copy under construction after a failed install; true when nothing of it is left. While no model is
     * seen in its place it may be the last one: when the earlier copy could not be put back, or when it is not known
     * what this one is worth, everything stays and the next [heal] brings one home.
     */
    fun dropNext(id: String): Boolean = synchronized(folder) {
        val spare = looks.at(archiveOf(home(id))).isFilled == true ||
            (looks.at(archiveOf(old(id))).isFilled == false && worthOf(next(id)) != Worth.NOT_KNOWN)
        !spare || looks.at(next(id)) is Look.NotThere || remove(next(id))
    }

    /**
     * The user's delete of [id]: what waits in staging goes first, because it would come back otherwise. An archive an
     * earlier version moved aside stays, so the unpacked files it would come back to go before the installed archive.
     * True when an installed folder was there and nothing is left.
     */
    fun deleteAll(id: String): Boolean = synchronized(folder) {
        val left = listOf(next(id), old(id)).filter { looks.at(it) !is Look.NotThere }.count { !removed(it) }
        if (backup(id).exists() && filesOf(home(id)).exists()) removed(filesOf(home(id)))
        looks.at(home(id)) !is Look.NotThere && remove(home(id)) && left == 0
    }

    /** A load's delete of the installed copy it judged bad: only that copy, and only while it is still that one. */
    fun deleteJudged(id: String, seen: Int): Boolean = ifSame(id, seen) { remove(home(id)) } ?: false

    private fun home(id: String): File = File(root, id)

    private fun filesOf(copy: File): File = File(copy, LocalModelStore.EXTRACTED_DIR)

    private fun archiveOf(copy: File): File = File(copy, LocalModelStore.ARCHIVE_NAME)

    /** What a copy in staging is worth as the installed model. */
    private enum class Worth {
        /** It has an archive, and its stamp names four files of the right size. The stamp is written last. */
        WHOLE,

        /** It has an archive and a stamp that says nothing, so it was finished once; the load finds out whether it is good. */
        FINISHED,

        /** It has an archive, but no stamp, or files the stamp does not fit. */
        ARCHIVE,

        /** It was seen to have no archive. */
        NOTHING,

        /** A look at it failed. */
        NOT_KNOWN,
    }

    private fun worthOf(copy: File): Worth {
        val archive = looks.at(archiveOf(copy)).isFilled ?: return Worth.NOT_KNOWN
        if (!archive) return Worth.NOTHING
        val record = looks.record(File(filesOf(copy), UnpackedStamp.FILE_NAME))
        if (record.look is Look.NotKnown) return Worth.NOT_KNOWN
        if (record.look is Look.NotThere) return Worth.ARCHIVE
        val stamp = record.text?.let { UnpackedStamp.parse(it) } ?: return Worth.FINISHED
        val check = stamp.check(filesOf(copy), looks)
        if (check !is UnpackedStamp.Check.Mismatch) return Worth.WHOLE
        return if (check.seen) Worth.ARCHIVE else Worth.NOT_KNOWN
    }

    /** Runs only when home was seen to hold no archive, so what stands there is no model. The answers are those of [heal]. */
    private fun bringHome(id: String): Boolean? {
        val next = worthOf(next(id))
        val old = worthOf(old(id))
        val copy = when {
            next == Worth.WHOLE -> next(id)
            old == Worth.WHOLE -> old(id)
            next == Worth.NOT_KNOWN || old == Worth.NOT_KNOWN -> return null
            else -> {
                val fits = backupFits(id) ?: return null
                if (fits) return moved(id, backup(id), archiveOf(home(id)))
                if (old != Worth.NOTHING) old(id) else if (next == Worth.FINISHED) next(id) else return false
            }
        }
        if (looks.at(home(id)) is Look.There && !remove(home(id))) return null
        return moved(id, copy, home(id))
    }

    /** True when only the archive went aside and its unpacked files are still at home; null when that is not known. */
    private fun backupFits(id: String): Boolean? {
        val archive = looks.at(backup(id)).isFilled
        if (archive != true) return archive
        return when (val files = looks.at(filesOf(home(id)))) {
            is Look.There -> !files.isFile
            Look.NotThere -> false
            Look.NotKnown -> null
        }
    }

    private fun moved(id: String, from: File, to: File): Boolean? = if (move(id, from, to)) true else null

    private fun move(id: String, from: File, to: File): Boolean {
        if (!rename(from, to)) return false
        folder.swaps[id] = swaps(id) + 1
        return true
    }

    private fun removed(left: File): Boolean =
        try {
            remove(left)
        } catch (e: Exception) {
            false
        }

    /** What every store object on one models folder shares; it is also the lock. */
    private class Folder {
        val swaps = HashMap<String, Int>()
    }

    private companion object {
        const val NEXT_SUFFIX = ".next"
        const val OLD_SUFFIX = ".old"

        val folders = ConcurrentHashMap<String, Folder>()

        /** One path can be written in more than one way; the canonical form is the same for all of them. */
        fun folderOf(root: File): Folder {
            val path = try {
                root.canonicalPath
            } catch (e: IOException) {
                root.absolutePath
            }
            return folders.computeIfAbsent(path) { Folder() }
        }
    }
}
