package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry

/**
 * The bounds one unpack works within.
 *
 * Every figure is above what the real archive measures, and each byte figure
 * is below twice that, so a damaged or hostile archive is stopped early and a
 * real one never is.
 *
 * @property maxEntries most entries the archive may have (pseudo headers are not counted).
 * @property maxEntryBytes largest size any one entry may declare, written or skipped.
 * @property maxWrittenBytes most bytes that may be written to disk in all.
 * @property maxStreamBytes most bytes the decompressor may produce in all, skipped entries included.
 * @property maxPathLength longest entry name, in characters, as it appears in the header.
 * @property maxDepth most path segments in a name, the top directory included.
 */
internal data class ExtractionLimits(
    val maxEntries: Int,
    val maxEntryBytes: Long,
    val maxWrittenBytes: Long,
    val maxStreamBytes: Long,
    val maxPathLength: Int,
    val maxDepth: Int,
)

/**
 * The exact files an unpack writes for one model.
 *
 * The four names are the only names ever written, and they are written under
 * these names whatever the matching archive entry is called.
 *
 * @property encoder the encoder network file.
 * @property decoder the decoder network file.
 * @property joiner the joiner network file.
 * @property tokens the token table file.
 * @property limits the bounds for this model's archive.
 */
internal data class ExtractionProfile(
    val encoder: String,
    val decoder: String,
    val joiner: String,
    val tokens: String,
    val limits: ExtractionLimits,
) {
    /** The four file names, in role order: encoder, decoder, joiner, tokens. */
    val files: List<String>
        get() = listOf(encoder, decoder, joiner, tokens)
}

/**
 * The unpack profile of each model the module can install.
 *
 * A profile is built from the model's registry entry: its four file names and its limits. A model with no profile
 * cannot be unpacked and is refused before any download. Compiled by the project's CI build and exercised by the
 * module's unit tests; its behaviour on a device is not measured.
 */
internal object ExtractionProfiles {
    /** The longest entry name allowed, in characters; the registry holds no path length, so one figure serves every model. */
    private const val MAX_PATH_LENGTH = 128

    /**
     * The profile the file names and limits of [entry] give, or null when it lacks either or is not supported. The
     * keyword model has no speech model type and no language, so that last question is not asked of it.
     */
    fun forEntry(entry: ModelEntry): ExtractionProfile? {
        val files = entry.files ?: return null
        val limits = entry.limits ?: return null
        if (entry.id != KEYWORD_MODEL_ID && !entry.isSupported) return null
        return ExtractionProfile(
            encoder = files.encoder,
            decoder = files.decoder,
            joiner = files.joiner,
            tokens = files.tokens,
            limits = ExtractionLimits(
                maxEntries = limits.maxEntries,
                maxEntryBytes = limits.maxEntryBytes,
                maxWrittenBytes = limits.maxWrittenBytes,
                maxStreamBytes = limits.maxStreamBytes,
                maxPathLength = MAX_PATH_LENGTH,
                maxDepth = limits.maxDepth,
            ),
        )
    }

    /**
     * The profile of the entry [lookup] gives for [modelId] (the speech list of the registry by default), or null
     * when there is none. The keyword model stands in its own list, so it is looked up there when [lookup] does not
     * know it or gives an entry without files or limits.
     */
    fun forModel(modelId: String, lookup: (String) -> ModelEntry? = ModelRegistry::byId): ExtractionProfile? =
        lookup(modelId)?.let(::forEntry)
            ?: if (modelId == KEYWORD_MODEL_ID) ModelRegistry.byKeywordId(modelId)?.let(::forEntry) else null
}
