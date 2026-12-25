package dev.breaker.shared.models

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the generated model registry (ADR-016): the app names
 * models through these constants, so the constants are the contract.
 *
 * The models.yaml file is read here only as plain lines (an `id:` scan),
 * never by a YAML parser — the no-runtime-YAML rule (ADR-016) is about the
 * phone, and the Python contract test owns the yaml<->kotlin drift check.
 */
class ModelRegistryTest {

    private fun modelsYaml(): List<String> {
        // The build passes the module root as a test property (build.gradle.kts)
        // so the test never has to guess where it is running from.
        val root = System.getProperty("breaker.moduleRoot")
        assertNotNull("the build must set the breaker.moduleRoot test property", root)
        return File(root, "models.yaml").readLines()
    }

    /**
     * The ids of the sequence items under the top-level `models:` key, in file
     * order. Anchored to the indent of the first item: block-scalar content
     * (a `notes: >-` body) is prose and is indented deeper, so a notes line
     * that happens to read like `- id: ...` cannot pass for an entry. The list
     * ends at the next top-level key (`keyword_models:` follows it), so the
     * keyword entries are not counted as speech entries.
     */
    private fun yamlIds(lines: List<String> = modelsYaml()): List<String> {
        val modelsAt = lines.indexOfFirst { it == "models:" }
        require(modelsAt >= 0) { "models.yaml has no top-level `models:` key" }
        val body = lines.drop(modelsAt + 1).takeWhile { !TOP_KEY.containsMatchIn(it) }
        val itemIndent = body
            .firstOrNull { ITEM_START.containsMatchIn(it) }
            ?.takeWhile { it == ' ' }?.length
            ?: return emptyList()
        val item = Regex("""^ {${itemIndent}}-\s+id:\s*(\S+)\s*$""")
        return body.mapNotNull { item.find(it)?.groupValues?.get(1) }
    }

    // A line that starts in column 0 with a key: the end of the list above it.
    private val TOP_KEY = Regex("""^[A-Za-z_][A-Za-z0-9_]*:""")

    // `\s*`, not `\s+`: a sequence written at column 0 is legal YAML, and a
    // `\s+` here made firstOrNull return null, i.e. a populated registry
    // reported as having no entries at all. The anchor that keeps notes-body
    // prose out is the indent of the first item, which yamlIds reads from here.
    private val ITEM_START = Regex("""^\s*-\s+""")

    @Test
    fun byIdReturnsTheKnownModelWithItsPinnedFields() {
        val entry = ModelRegistry.byId("small")
        assertNotNull("byId must find the 'small' entry", entry)
        val e = entry!!
        assertEquals("small", e.id)
        assertEquals(ModelFamily.SHERPA_ONNX, e.family)
        assertEquals(
            "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/191972150",
            e.url,
        )
        assertEquals(
            "b97e7ff75a27136f4dd33c99bb7d5f493094397501be4739578c6cd95ea7f422",
            e.sha256,
        )
        assertEquals(349, e.sizeMb)
        assertEquals("Apache-2.0", e.licence)
        assertEquals(true, e.hosted)
        assertEquals("asr-models", e.release)
    }

    @Test
    fun byIdReturnsNullForAnUnknownId() {
        assertNull("the app refuses unknown model ids", ModelRegistry.byId("nope"))
        assertNull(ModelRegistry.byId("SMALL"))
    }

    @Test
    fun allListsEveryEntryInModelsYamlOrder() {
        assertEquals("ALL must list exactly the models.yaml entries, in file order",
            yamlIds(),
            ModelRegistry.ALL.map { it.id },
        )
    }

    @Test
    fun aNotesBlockScalarCannotBeCountedAsAnEntry() {
        // The shape mirrors models.yaml: one entry under `models:`, whose
        // `notes: >-` folded scalar carries free text that itself looks like
        // sequence items. Those lines are prose, not registry entries.
        val yaml = listOf(
            "models:",
            "  - id: small",
            "    notes: >-",
            "      - id: phantom-one",
            "      - id: phantom-two",
            "",
        )
        assertEquals(
            "only the indented item under `models:` is an entry; notes text is not",
            listOf("small"),
            yamlIds(yaml),
        )
    }

    @Test
    fun aSequenceItemAtColumnZeroIsStillAnEntry() {
        // `models:` with its sequence at column 0 is legal YAML and is how a
        // hand-written registry often reads. Reporting zero entries for it
        // would make a populated registry look empty.
        val yaml = listOf(
            "models:",
            "- id: small",
            "  size_mb: 349",
            "- id: tiny",
            "  size_mb: 12",
            "",
        )
        assertEquals(
            "a sequence written at column 0 is still a sequence under `models:`",
            listOf("small", "tiny"),
            yamlIds(yaml),
        )
    }

    @Test
    fun aKeywordListAfterTheSpeechListIsNotCountedAsSpeechEntries() {
        // models.yaml carries `keyword_models:` after `models:`; its items sit at
        // the same indent, so only the top-level key between them separates them.
        val yaml = listOf(
            "models:",
            "  - id: small",
            "    size_mb: 349",
            "# a comment line between the lists",
            "keyword_models:",
            "  - id: kws-example",
            "    size_mb: 15",
            "",
        )
        assertEquals(
            "the speech list ends at the next top-level key",
            listOf("small"),
            yamlIds(yaml),
        )
    }

    @Test
    fun everySha256Is64LowercaseHex() {
        for (e in ModelRegistry.ALL) {
            assertTrue("sha256 of ${e.id} must be 64 lowercase hex, was ${e.sha256}",
                e.sha256.matches(Regex("[0-9a-f]{64}")))
        }
    }
}
