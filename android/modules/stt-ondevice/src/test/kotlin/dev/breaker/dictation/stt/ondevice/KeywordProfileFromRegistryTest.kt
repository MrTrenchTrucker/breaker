package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelFiles
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The keyword model's unpack profile is read from its registry entry, like the profile of every other model. */
class KeywordProfileFromRegistryTest {

    private val registered = checkNotNull(ModelRegistry.byKeywordId(KEYWORD_MODEL_ID))

    @Test
    fun `the registry gives the four names and the bounds the archive was measured for`() {
        val profile = checkNotNull(ExtractionProfiles.forModel(KEYWORD_MODEL_ID))
        assertEquals("encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx", profile.encoder)
        assertEquals("decoder-epoch-12-avg-2-chunk-16-left-64.onnx", profile.decoder)
        assertEquals("joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx", profile.joiner)
        assertEquals("tokens.txt", profile.tokens)
        assertEquals(32, profile.limits.maxEntries)
        assertEquals(16L * 1_048_576L, profile.limits.maxEntryBytes)
        assertEquals(8L * 1_048_576L, profile.limits.maxWrittenBytes)
        assertEquals(32L * 1_048_576L, profile.limits.maxStreamBytes)
        assertEquals(128, profile.limits.maxPathLength)
        assertEquals(4, profile.limits.maxDepth)
    }

    @Test
    fun `an entry with other names and bounds gives another profile`() {
        val limits = checkNotNull(registered.limits).copy(maxEntries = 7)
        val entry = registered.copy(files = ModelFiles("e.onnx", "d.onnx", "j.onnx", "t.txt"), limits = limits)
        val direct = checkNotNull(ExtractionProfiles.forEntry(entry))
        val looked = checkNotNull(ExtractionProfiles.forModel(KEYWORD_MODEL_ID) { if (it == KEYWORD_MODEL_ID) entry else null })
        for (profile in listOf(direct, looked)) {
            assertEquals(listOf("e.onnx", "d.onnx", "j.onnx", "t.txt"), profile.files)
            assertEquals(7, profile.limits.maxEntries)
        }
    }

    @Test
    fun `an entry without names or bounds falls back to the registry and only for the keyword model`() {
        val bare = registered.copy(files = null, limits = null)
        assertEquals("tokens.txt", checkNotNull(ExtractionProfiles.forModel(KEYWORD_MODEL_ID) { bare }).tokens)
        assertNull("no names, no profile", ExtractionProfiles.forEntry(registered.copy(files = null)))
        assertNull("no bounds, no profile", ExtractionProfiles.forEntry(registered.copy(limits = null)))
        assertNull("another id gets nothing from the keyword list", ExtractionProfiles.forModel("other") { null })
        assertNull("another model must be supported", ExtractionProfiles.forEntry(registered.copy(id = "other")))
    }
}
