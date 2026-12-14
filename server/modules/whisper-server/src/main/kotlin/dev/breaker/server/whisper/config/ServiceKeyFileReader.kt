package dev.breaker.server.whisper.config

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * Reads the service key that sync-api made and keeps in its key file (sync-api's ServiceKeyFile).
 * whisper-server only reads that file; it never makes, changes or removes it. The read rules are
 * sync-api's own, kept here as a copy because a module never imports another (AGENTS.md rule 3):
 * the file is not read when it is larger than a key, it must be readable and writable by its
 * owner only, and it must hold exactly 43 characters of the URL-safe base64 alphabet, with one
 * trailing newline allowed. The key text never appears in a refusal.
 */
internal object ServiceKeyFileReader {
    private const val KEY_LENGTH = 43
    private const val MAX_FILE_BYTES = KEY_LENGTH + 1
    private const val NEWLINE = 0x0A

    private val GROUP_OR_OTHER: Set<PosixFilePermission> = setOf(
        PosixFilePermission.GROUP_READ,
        PosixFilePermission.GROUP_WRITE,
        PosixFilePermission.GROUP_EXECUTE,
        PosixFilePermission.OTHERS_READ,
        PosixFilePermission.OTHERS_WRITE,
        PosixFilePermission.OTHERS_EXECUTE,
    )

    /** The key in [path]; throws IllegalStateException naming [variable] and the path on any problem. */
    fun read(variable: String, path: Path): String {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            refuse(variable, path, "does not exist or is not a regular file")
        }
        // Checks in this order: size (the file is not read when it is too large), mode, then shape.
        val size = try {
            Files.size(path)
        } catch (_: IOException) {
            refuse(variable, path, "could not be read")
        }
        if (size > MAX_FILE_BYTES) {
            refuse(variable, path, "is larger than a key and was not read")
        }
        checkOwnerOnly(variable, path)
        val bytes = try {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(MAX_FILE_BYTES + 1) }
        } catch (_: IOException) {
            refuse(variable, path, "could not be read")
        }
        if (bytes.size > MAX_FILE_BYTES) {
            refuse(variable, path, "is larger than a key and was not read")
        }
        return parseKey(variable, path, bytes)
    }

    private fun checkOwnerOnly(variable: String, path: Path) {
        val permissions = try {
            Files.getPosixFilePermissions(path)
        } catch (_: UnsupportedOperationException) {
            refuse(variable, path, "cannot be checked because the file system has no POSIX permissions")
        } catch (_: IOException) {
            refuse(variable, path, "could not be read")
        }
        if (permissions.any { it in GROUP_OR_OTHER }) {
            refuse(
                variable,
                path,
                "must be readable and writable by its owner only, but its mode is ${PosixFilePermissions.toString(permissions)}",
            )
        }
    }

    private fun parseKey(variable: String, path: Path, bytes: ByteArray): String {
        val end = if (bytes.isNotEmpty() && bytes[bytes.size - 1].toInt() == NEWLINE) bytes.size - 1 else bytes.size
        if (end != KEY_LENGTH) {
            refuse(variable, path, "is not a well-formed service key")
        }
        for (index in 0 until end) {
            if (!isAlphabet(bytes[index].toInt() and 0xFF)) {
                refuse(variable, path, "is not a well-formed service key")
            }
        }
        return String(bytes.copyOf(end), Charsets.US_ASCII)
    }

    private fun isAlphabet(code: Int): Boolean =
        code in 0x41..0x5A || code in 0x61..0x7A || code in 0x30..0x39 || code == 0x5F || code == 0x2D

    private fun refuse(variable: String, path: Path, reason: String): Nothing =
        throw IllegalStateException("$variable: the service key file $path $reason")
}
