package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.VoiceSensitivity
import dev.breaker.dictation.stt.ondevice.KeywordTuning

/**
 * The boost and the threshold that each Voice control level writes on every keyword line.
 *
 * The pairs come from a replay of public speech and synthetic clips against the keyword model, run on a CPU. The
 * results on a real phone and with the owner's own voice are not measured here. NORMAL writes no numbers, so the
 * engine's own defaults apply.
 */
internal object VoiceTuning {

    /** The pair of the low level: a lower boost and a higher threshold, so fewer phrases are heard. */
    val LOW: KeywordTuning = KeywordTuning(boost = 1.0f, threshold = 0.5f)

    /** The pair of the high level: a higher boost and a lower threshold, so more phrases are heard. */
    val HIGH: KeywordTuning = KeywordTuning(boost = 2.0f, threshold = 0.10f)

    /** The tuning that [level] writes on each keyword line: null for NORMAL, which writes no numbers. */
    fun tuningFor(level: VoiceSensitivity): KeywordTuning? = when (level) {
        VoiceSensitivity.LOW -> LOW
        VoiceSensitivity.NORMAL -> null
        VoiceSensitivity.HIGH -> HIGH
    }
}
