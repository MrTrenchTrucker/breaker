package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.model.withWiped
import dev.breaker.dictation.core.port.CredentialVault
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * A written record that did not come back identical when it was read through the reader path
 * before the rename. Named, so a caller can tell "the write did not verify" from an ordinary
 * I/O failure, and thrown before the target file is touched: the old value is still in place.
 */
internal class VaultWriteFailedException(message: String) : IOException(message)

/**
 * A [CredentialVault] backed by one file in the app's files directory, sealed by a [SessionSeal]
 * that carries its own purpose text, so this file and the session file cannot be swapped.
 *
 * **Every write is FORMAT 2.** The plain record is 105 bytes: one format byte (2), four bytes of
 * key version (big-endian), the 32 byte data key, the 32 byte box key, four bytes of previous key
 * version and the 32 byte previous data key - in that order, the previous key stored plain inside
 * the same Keystore-sealed record and nowhere else. One writer, one shape: which format a file is
 * can no longer be inferred from its content. Sealed by [SessionSeal] the record is 134 bytes.
 *
 * A FORMAT 1 record (plain 69 bytes, sealed 98, no previous slot) is a pre-upgrade record: it is
 * still **read**, with the current DEK and box key returned byte for byte. `saveKeys` upgrades it
 * on the first save, which is why every login exercises the FORMAT 2 writer.
 *
 * **The previous key slot.** An empty slot is previous version 0 plus 32 zero bytes, and the reader
 * treats version 0 as absence: no previous key at all, never a 32-zero-byte key. A slot with a
 * version is bounded by the reader: only `1 <= previous < current` is a record, anything else is
 * refused, never coerced.
 *
 * **Writes verify before they are irreversible.** A write goes to a temporary file beside the
 * target, fsyncs it, re-reads the temporary file through the same reader path and checks the
 * record that comes back - version, data key, box key and previous slot - is the one written, and
 * only then renames it over the target. A record that does not verify never
 * reaches the target: the temporary file is dropped, the old value is untouched and a
 * [VaultWriteFailedException] is thrown.
 *
 * The renamed record is then read back from the target itself and checked the same way, so a write
 * that would leave the file unreadable - one that persists nothing, or something the reader refuses
 * - is a [VaultWriteFailedException] and never a silent success.
 *
 * A read never throws: anything that does not open, is not one of the two exact sealed sizes, or
 * does not have the exact plain shape gives null. The sealed size is checked **before** the seal
 * is called - exactly 98 or 134 bytes and nothing else - so a record of any other size never
 * reaches the unsealer.
 */
internal class CredentialFileVault(
    private val file: File,
    private val seal: SessionSeal,
) : CredentialVault {

    override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: PreviousKeySlot) {
        val dek: ByteArray = keys.dek.bytes
        require(dek.size == KEY_BYTES) { "the data key has the wrong length" }
        require(keyVersion >= 0) { "the key version is negative" }
        val box: ByteArray = keys.boxPrivateKey.copyBytes()
        val plain: ByteArray = ByteArray(RECORD_BYTES)
        var carried: StoredAccountKeys? = null
        var carriedCopy: ByteArray? = null
        var zeroed: ByteArray? = null
        var written: StoredAccountKeys? = null
        try {
            val slot: Slot = when (previous) {
                is PreviousKeySlot.Keep -> {
        carried = readKeys()
        val held: DataEncryptionKey? = carried?.previousDek
        val heldVersion: Int? = carried?.previousKeyVersion
        if (held == null || heldVersion == null) {
        val empty = ByteArray(KEY_BYTES)
        zeroed = empty
        Slot(ABSENT_VERSION, empty)
        } else {
        // The copy the reader handed us is a live previous data key, so it is
        // tracked and zeroed below with the others: a carried previous key must
        // not outlive the save as an unreachable array.
        val carriedPrevious = held.bytes
        carriedCopy = carriedPrevious
        Slot(heldVersion, carriedPrevious)
        }
        }
                is PreviousKeySlot.Set -> {
        zeroed = previous.bytes()
        Slot(previous.version, zeroed)
        }
                is PreviousKeySlot.Drop -> {
        zeroed = ByteArray(KEY_BYTES)
        Slot(ABSENT_VERSION, zeroed)
        }
            }
            // The holder takes its own copy of both keys, so the caller's arrays are never held and never
            // zeroed here; wiping the caller's keys is the caller's to do, after the save returns.
            written = if (slot.version == ABSENT_VERSION) {
                StoredAccountKeys(keys, keyVersion)
            } else {
                DataEncryptionKey(slot.bytes).withWiped { slotKey ->
                    StoredAccountKeys(keys, keyVersion, slotKey, slot.version)
                }
            }
            plain[0] = FORMAT.toByte()
            for (i in 0 until VERSION_BYTES) {
                plain[1 + i] = (keyVersion ushr (BITS_PER_BYTE * (VERSION_BYTES - 1 - i))).toByte()
            }
            System.arraycopy(dek, 0, plain, DEK_START, KEY_BYTES)
            System.arraycopy(box, 0, plain, BOX_START, KEY_BYTES)
            for (i in 0 until VERSION_BYTES) {
                plain[PREV_VERSION_START + i] =
        (slot.version ushr (BITS_PER_BYTE * (VERSION_BYTES - 1 - i))).toByte()
            }
            System.arraycopy(slot.bytes, 0, plain, PREV_DEK_START, KEY_BYTES)
            save(written) { seal.seal(plain) }
        } finally {
            plain.fill(0)
            box.fill(0)
            carriedCopy?.fill(0)
            zeroed?.fill(0)
            carried?.wipe()
            written?.wipe()
        }
    }

    override fun readKeys(): StoredAccountKeys? = readFrom(file)

    override fun wipeAll() {
        // A save cut short leaves the keys in the temporary file too.
        val kept = listOf(file, File(file.path + TEMP_SUFFIX)).filter { !it.delete() && it.exists() }
        if (kept.isNotEmpty()) throw IOException("could not delete " + kept.first().name)
    }

    /**
     * Seals the record [plain] builds, writes it to a temporary file beside the target, fsyncs it,
     * re-reads the temporary file through the reader path, checks [written] is the record that
     * came back, and only then renames the temporary file over the target.
     * Anything that fails before the rename leaves the old value in place and no temporary file.
     */
    private fun save(written: StoredAccountKeys, record: () -> ByteArray) {
        val folder: File = file.absoluteFile.parentFile ?: throw IOException("no folder")
        Files.createDirectories(folder.toPath())
        val temp: File = File(folder, file.name + TEMP_SUFFIX)
        try {
            val sealed: ByteArray = record()
            if (sealed.size > SIZE_LIMIT) throw IOException("record too large")
            FileOutputStream(temp).use { stream ->
                stream.write(sealed)
                stream.fd.sync()
            }
            sealed.fill(0)
            val readBack: StoredAccountKeys? = readFrom(temp)
            if (readBack == null || !sameRecord(readBack, written)) {
                throw VaultWriteFailedException("the written record did not verify")
            }
            readBack.wipe()
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            // The temp proves the bytes, the disk proves the record. A record read back from
            // the temp is not a record read back from the file, and a save that silently persists
            // nothing would still pass the temp check, so the record is read back from the file
            // that now sits on disk and it must carry exactly what it was asked to store.
            val onDisk = readFrom(file)
            if (onDisk == null || !sameRecord(onDisk, written)) {
                throw VaultWriteFailedException("the record did not read back from disk")
            }
            onDisk.wipe()
        } catch (e: IOException) {
            discard(temp)
            throw e
        }
    }

    /** Reads the record at [path], or null when it is not one of the two exact legal shapes. */
    private fun readFrom(path: File): StoredAccountKeys? {
        if (!path.isFile) return null
        if (path.length() > SIZE_LIMIT) return null
        val sealed: ByteArray = path.readBytes()
        if (sealed.size != SEALED_ONE && sealed.size != SEALED_TWO) return null
        var plain: ByteArray? = null
        try {
            plain = seal.unseal(sealed)
            sealed.fill(0)
            return parse(plain)
        } catch (e: Exception) {
            return null
        } finally {
            plain?.fill(0)
        }
    }

    /** A new holder for the plain record, or null when its shape is not one of the two. */
    private fun parse(plain: ByteArray): StoredAccountKeys? = parsePlainRecord(plain)

    /** True when [read] is the record that was written, byte for byte, in all three slots. */
    private fun sameRecord(read: StoredAccountKeys, written: StoredAccountKeys): Boolean =
        sameStoredRecord(read, written)

    /** Drops a leftover temporary file; safe to call when it was never created. */
    private fun discard(temp: File) = discardTemporary(temp)


    /** The previous-key slot a write will store, resolved from the caller's signal. */
    private class Slot(val version: Int, val bytes: ByteArray)

    companion object {
        private const val TEMP_SUFFIX: String = ".tmp"

        /** 64 KiB cap: a file larger than this is unreadable, untouched, never read into memory. */
        private const val SIZE_LIMIT: Long = 65536L
    }
}
