package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pin of one download, and the registry entry it turns into. */
class ResolvedPinTest {

    private val digest = "ab".repeat(32)
    private val address = "https://server.example/v1/models/files/$digest"

    private fun pin(sha256: String = digest, sizeBytes: Long = 1L) = ResolvedPin(address, sha256, sizeBytes, PinSource.SERVER)

    @Test
    fun `applying a pin changes the address, the digest and both sizes, and nothing else`() {
        for (entry in ModelRegistry.ALL + ModelRegistry.KEYWORD_MODELS) {
            val resolved = pin(sizeBytes = 488_343_609L).applyTo(entry)
            val expected = entry.copy(url = address, sha256 = digest, sizeBytes = 488_343_609L, sizeMb = 466)
            assertEquals("entry '${entry.id}'", expected, resolved)
        }
    }

    @Test
    fun `the size in MiB is rounded up and stops at the largest Int`() {
        val mib = 1_048_576L
        val cases = listOf(
            1L to 1, mib - 1L to 1, mib to 1, mib + 1L to 2, 466L * mib to 466, 466L * mib + 1L to 467,
            (1L shl 53) to Int.MAX_VALUE, Long.MAX_VALUE to Int.MAX_VALUE,
        )
        for ((bytes, mebibytes) in cases) {
            assertEquals("$bytes bytes", mebibytes, pin(sizeBytes = bytes).applyTo(ModelRegistry.SMALL).sizeMb)
        }
    }

    @Test
    fun `the download cap of a resolved entry covers its bytes`() {
        val limits = DownloadLimits()
        for (bytes in listOf(1L, 1_048_576L, 1_048_577L, 488_343_609L, 610_314_863L)) {
            val cap = limits.modelCapBytes(pin(sizeBytes = bytes).applyTo(ModelRegistry.SMALL))
            assertTrue("a cap of $cap bytes cuts off a file of $bytes", cap >= bytes)
        }
    }

    @Test
    fun `a pin that could not be checked cannot be made, and the message does not repeat it`() {
        val digests = listOf("", "abc", digest.dropLast(1), digest + "a", digest.uppercase(), "g".repeat(64), "\u0661".repeat(64))
        for (bad in digests) {
            val thrown = assertThrows("digest '$bad'", IllegalArgumentException::class.java) { pin(sha256 = bad) }
            assertFalse("the message repeats '$bad'", bad.isNotEmpty() && thrown.message.orEmpty().contains(bad))
        }
        for (size in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertThrows("size $size", IllegalArgumentException::class.java) { pin(sizeBytes = size) }
        }
    }
}
