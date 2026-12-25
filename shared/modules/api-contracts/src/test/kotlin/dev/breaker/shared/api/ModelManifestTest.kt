package dev.breaker.shared.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model manifest carries the bounds of the spec in its init blocks: the one format that exists, and archives of
 * at least one byte. Anything else is refused with an IllegalArgumentException naming the field.
 */
class ModelManifestTest {

    private fun entry(size: Long): ModelManifestEntry =
        ModelManifestEntry(
            "model.tar.bz2",
            "a".repeat(64),
            size,
            "/v1/models/files/" + "a".repeat(64),
            null,
            "github",
            "asr-models",
            7L,
            "2026-12-24T15:10:48Z",
            "2026-12-25T03:00:00Z",
        )

    private fun manifest(format: Int): ModelManifest =
        ModelManifest(
            format,
            "2026-12-25T03:00:00Z",
            listOf(entry(1L)),
            listOf(ModelManifestFetch("other.tar.bz2", "2026-12-25T02:59:00Z")),
        )

    private fun assertRefused(claim: String, field: String, build: () -> Unit) {
        val refusal = runCatching(build).exceptionOrNull()
        assertTrue("$claim must be refused but gave $refusal", refusal is IllegalArgumentException)
        assertTrue("$claim names the field: ${refusal?.message}", refusal?.message.orEmpty().contains(field))
    }

    @Test
    fun `a manifest of format 1 keeps its copies and its running downloads`() {
        val built = manifest(1)
        assertEquals("copies", listOf("model.tar.bz2"), built.models.map { it.archiveName })
        assertEquals("size", 1L, built.models.single().sizeBytes)
        assertNull("the first copy replaced nothing", built.models.single().previousSha256)
        assertEquals("running downloads", listOf("other.tar.bz2"), built.fetching.map { it.archiveName })
    }

    @Test
    fun `any other format is refused`() {
        for (format in listOf(0, 2, -1)) {
            assertRefused("format $format", "format") { manifest(format) }
        }
    }

    @Test
    fun `an archive without a byte is refused`() {
        for (size in listOf(0L, -5L)) {
            assertRefused("size $size", "sizeBytes") { entry(size) }
        }
    }
}
