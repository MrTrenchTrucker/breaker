package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.model.withWiped
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * The record-shape and clean-up rules of [CredentialFileVault], in their own file so that the
 * vault stays under the 300 line cap. Three of the vault's own private members were MOVED here and
 * RENAMED, their bodies identical apart from that: parse -> parsePlainRecord, sameRecord ->
 * sameStoredRecord, discard -> discardTemporary. The vault calls them under the new names from the
 * same package. The lengths and offsets were also its own companion constants and are declared here
 * once, internal to this module, read by both the reader checking a file and the writer producing
 * one, so they cannot drift apart.
 */

/** The format a pre-upgrade record is written in. Read, never written by this vault. */
internal const val FORMAT_ONE: Int = 1

/** The format this vault writes. One writer, one shape. */
internal const val FORMAT: Int = 2

/** The previous key version that means "no previous key is stored". */
internal const val ABSENT_VERSION: Int = 0

internal const val VERSION_BYTES: Int = 4
internal const val KEY_BYTES: Int = 32
internal const val BITS_PER_BYTE: Int = 8
internal const val BYTE_MASK: Int = 0xFF

/** Where the data key starts in the plain record: after the format byte and the version. */
internal const val DEK_START: Int = 1 + VERSION_BYTES
internal const val BOX_START: Int = DEK_START + KEY_BYTES

/** Where the previous key version starts, after the box key of either format. */
internal const val PREV_VERSION_START: Int = BOX_START + KEY_BYTES
internal const val PREV_DEK_START: Int = PREV_VERSION_START + VERSION_BYTES

/** The exact length of a FORMAT 1 plain record: 1 + 4 + 32 + 32. */
internal const val RECORD_ONE: Int = BOX_START + KEY_BYTES

/**
 * The exact length of a FORMAT 2 plain record: the FORMAT 1 length, four more bytes of previous
 * key version and 32 more bytes of previous data key.
 */
internal const val RECORD_BYTES: Int = PREV_DEK_START + KEY_BYTES

/** The seal's overhead: one format byte of its own, 12 IV bytes and a 16 GCM tag. */
internal const val SEAL_OVERHEAD_BYTES: Int = 29

/** The exact sealed length of a FORMAT 1 record: 69 plain bytes plus the 29 seal bytes. */
internal const val SEALED_ONE: Int = RECORD_ONE + SEAL_OVERHEAD_BYTES

/** The exact sealed length of a FORMAT 2 record: 105 plain bytes plus the 29 seal bytes. */
internal const val SEALED_TWO: Int = RECORD_BYTES + SEAL_OVERHEAD_BYTES

/** A new holder for the plain record, or null when its shape is not one of the two. */
internal fun parsePlainRecord(plain: ByteArray): StoredAccountKeys? {
    val format: Int = plain[0].toInt()
    val expected: Int = when (format) {
        FORMAT_ONE -> RECORD_ONE
        FORMAT -> RECORD_BYTES
        else -> return null
    }
    if (plain.size != expected) return null
    var version = 0
    for (i in 1..VERSION_BYTES) {
        version = (version shl BITS_PER_BYTE) or (plain[i].toInt() and BYTE_MASK)
    }
    if (version < 0) return null
    var previousVersion = 0
    if (format == FORMAT) {
        for (i in 0 until VERSION_BYTES) {
            previousVersion = (previousVersion shl BITS_PER_BYTE) or
                (plain[PREV_VERSION_START + i].toInt() and BYTE_MASK)
        }
        if (previousVersion < 0) return null
        if (previousVersion != ABSENT_VERSION && previousVersion >= version) return null
    }
    val dekBytes: ByteArray = plain.copyOfRange(DEK_START, DEK_START + KEY_BYTES)
    val boxBytes: ByteArray = plain.copyOfRange(BOX_START, BOX_START + KEY_BYTES)
    var previousBytes: ByteArray? = null
    if (format == FORMAT && previousVersion != ABSENT_VERSION) {
        previousBytes = plain.copyOfRange(PREV_DEK_START, PREV_DEK_START + KEY_BYTES)
    }
    val built = AccountKeys(DataEncryptionKey(dekBytes), BoxPrivateKey(boxBytes))
    try {
        val held: StoredAccountKeys = if (previousBytes == null) {
            StoredAccountKeys(built, version)
        } else {
            DataEncryptionKey(previousBytes).withWiped { previousKey ->
                StoredAccountKeys(built, version, previousKey, previousVersion)
            }
        }
        return held
    } finally {
        built.wipe()
        dekBytes.fill(0)
        boxBytes.fill(0)
        previousBytes?.fill(0)
    }
}

/** True when [read] is the record that was written, byte for byte, in all three slots. */
internal fun sameStoredRecord(read: StoredAccountKeys, written: StoredAccountKeys): Boolean {
    if (read.keyVersion != written.keyVersion) return false
    if (!read.keys.dek.bytes.contentEquals(written.keys.dek.bytes)) return false
    val readBox: ByteArray = read.keys.boxPrivateKey.copyBytes()
    val writtenBox: ByteArray = written.keys.boxPrivateKey.copyBytes()
    try {
        if (!readBox.contentEquals(writtenBox)) return false
    } finally {
        readBox.fill(0)
        writtenBox.fill(0)
    }
    if (read.previousKeyVersion != written.previousKeyVersion) return false
    val readPrevious: ByteArray? = read.previousDek?.bytes
    val writtenPrevious: ByteArray? = written.previousDek?.bytes
    if (readPrevious == null || writtenPrevious == null) {
        return readPrevious == null && writtenPrevious == null
    }
    return readPrevious.contentEquals(writtenPrevious)
}

/** Drops a leftover temporary file; safe to call when it was never created. */
internal fun discardTemporary(temp: File) {
    try {
        Files.deleteIfExists(temp.toPath())
    } catch (e: IOException) {
        // A leftover temporary file is overwritten by the next write.
    }
}
