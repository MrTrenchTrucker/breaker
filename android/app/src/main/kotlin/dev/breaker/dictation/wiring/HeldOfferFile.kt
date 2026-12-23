package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.updater.HeldOffer
import dev.breaker.dictation.updater.HeldOfferStore
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64

/**
 * Keeps the offered update in one small file, so the About screen can show the Install row in a new
 * process, before any check runs there.
 *
 * The file holds one constant first line, the version code, and then the version, the address, the digest, the
 * signature and the notes, one per line, each as base64 of its UTF-8 bytes, so any text is safe in a line.
 * A read rebuilds the offer and writes it out again in memory: the file counts only when the two are the
 * same bytes. A missing, longer, damaged or hand-edited file reads as nothing.
 *
 * A write goes to a temporary file beside the target and is then moved over it in one step, so a reader
 * never sees half an offer. An offer that cannot be written, or is too large for the file, is not kept, and
 * the one before it is removed: the server offers something else in its place. No call throws.
 *
 * The file is a hint for the screen and no proof: the install checks the download, the digest, the
 * signature and the version code of a kept offer as it does for any other.
 */
internal class HeldOfferFile(private val folder: File) : HeldOfferStore {

    /** The kept offer, or null when there is none or the file cannot be read as one. Never throws. */
    override fun load(): HeldOffer? =
        try {
            val path: Path = target()
            if (Files.size(path) > MAX_FILE_BYTES) null else decode(Files.readAllBytes(path))
        } catch (e: Exception) {
            null
        }

    /** Keeps [offer] in place of the one before it. Never throws. */
    override fun save(offer: HeldOffer) {
        val bytes: ByteArray = encode(offer)
        if (bytes.size > MAX_FILE_BYTES) {
            clear()
            return
        }
        val temp: Path = File(folder, FILE_NAME + TEMP_SUFFIX).toPath()
        try {
            Files.createDirectories(folder.toPath())
            Files.write(temp, bytes)
            Files.move(temp, target(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            discard(temp)
            clear()
        }
    }

    /** Forgets the kept offer. Never throws. */
    override fun clear() {
        discard(target())
    }

    private fun target(): Path = File(folder, FILE_NAME).toPath()

    private fun encode(offer: HeldOffer): ByteArray {
        val release: ReleaseInfo = offer.release
        val texts: List<String> = listOf(release.version, release.apkUrl, release.sha256, release.signature, release.notes)
        val lines: List<String> = listOf(FIRST_LINE, offer.versionCode.toString()) +
            texts.map { Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8)) }
        return lines.joinToString("\n").toByteArray(StandardCharsets.US_ASCII)
    }

    /** The offer in [bytes], or null when they are not exactly what [encode] writes for it. A damaged field may throw. */
    private fun decode(bytes: ByteArray): HeldOffer? {
        val lines: List<String> = String(bytes, StandardCharsets.US_ASCII).split('\n')
        if (lines.size != LINE_COUNT) return null
        val code: Long = lines[1].toLongOrNull() ?: return null
        if (code < 1L) return null
        val texts: List<String> = lines.drop(2).map { String(Base64.getDecoder().decode(it), StandardCharsets.UTF_8) }
        val offer = HeldOffer(ReleaseInfo(texts[0], texts[1], texts[2], texts[3], texts[4]), code)
        return if (encode(offer).contentEquals(bytes)) offer else null
    }

    private fun discard(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (e: Exception) {
            // best effort: the updater checks a kept offer against the installed build before it is shown
        }
    }

    private companion object {
        const val FILE_NAME: String = "update-held-offer"
        const val TEMP_SUFFIX: String = ".tmp"
        const val FIRST_LINE: String = "breaker-held-offer-1"
        const val LINE_COUNT: Int = 7
        const val MAX_FILE_BYTES: Int = 262_144
    }
}
