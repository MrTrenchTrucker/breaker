package dev.breaker.dictation.stt.ondevice

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** What one look at a path said. */
internal sealed class Look {
    /** Something of [size] bytes is there; [isFile] is true for a regular file. */
    class There(val isFile: Boolean, val size: Long) : Look()

    /** The path was seen to hold nothing. */
    object NotThere : Look()

    /** The look failed. It never counts as [NotThere]: nothing is deleted or written over because of it. */
    object NotKnown : Look()

    /** True for a regular file with at least one byte, false when something else was seen, null when it is not known. */
    val isFilled: Boolean?
        get() = when (this) {
            is There -> isFile && size > 0L
            NotThere -> false
            NotKnown -> null
        }
}

/** One small text record beside a model. [text] is null when it is not there or cannot be read; [look] says which. */
internal class RecordRead(val look: Look, val text: String?)

/**
 * The one way this module looks at a file before it deletes, moves or writes over a model. `File.exists`, `isFile` and
 * `length` answer false or 0 both for "not there" and for "could not be read"; here the two are different answers.
 *
 * @param attributesOf reads the attributes of one path and throws when it cannot; a test can make one look fail.
 */
internal class FileLook(private val attributesOf: (File) -> BasicFileAttributes = ::attributesOnDisk) {

    fun at(file: File): Look =
        try {
            val seen = attributesOf(file)
            Look.There(seen.isRegularFile, seen.size())
        } catch (e: NoSuchFileException) {
            Look.NotThere
        } catch (e: IOException) {
            // Nothing can stand below a plain file; every other failure leaves the question open.
            if (file.parentFile?.isFile == true) Look.NotThere else Look.NotKnown
        } catch (e: SecurityException) {
            Look.NotKnown
        }

    /** Reads the record [file]. Text that was read is proof enough that it is there. */
    fun record(file: File): RecordRead {
        val text = try {
            file.readText()
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
        return if (text == null) RecordRead(at(file), null) else RecordRead(Look.There(true, text.length.toLong()), text)
    }
}

/**
 * The two records of an installed copy as they were read: the [stampFile] beside its unpacked files and the [marker] beside
 * its archive. Both hold the digest the archive had when it was checked at its install. Only a record that is not there
 * counts as missing: after a power cut a small file is often there but empty or half written.
 */
internal class ModelRecords(private val stampFile: RecordRead, private val marker: RecordRead) {

    /** The stamp, or null when it cannot be used. */
    val stamp: UnpackedStamp? = stampFile.text?.let { UnpackedStamp.parse(it) }

    private val marked: String? = marker.text?.trim()?.takeIf(::isSha256Hex)

    /** The digests the usable records name; an archive that has one of them is the one that was installed. */
    val digests: List<String> = listOfNotNull(marked, stamp?.archiveDigest)

    /** True when a record is there, or may be there, and cannot be used. It leaves open what the archive is. */
    val leaveOpen: Boolean =
        (stamp == null && stampFile.look !is Look.NotThere) || (marked == null && marker.look !is Look.NotThere)

    /**
     * True when a record is there, none can be used, and each one that is there was read: they are empty or damaged and
     * will not get better. A record that could not be read may be good at the next look, so it does not count.
     */
    val areSpent: Boolean =
        digests.isEmpty() && leaveOpen && listOf(stampFile, marker).all { it.text != null || it.look is Look.NotThere }
}

/** The attributes of [file] as the file system gives them; links are followed. */
internal fun attributesOnDisk(file: File): BasicFileAttributes =
    Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
