package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.VoiceSensitivity
import dev.breaker.dictation.stt.ondevice.FixedPhrases
import dev.breaker.dictation.stt.ondevice.KeywordTuning
import dev.breaker.dictation.stt.ondevice.KeywordsFileText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Voice control levels and the pairs they write on the keyword lines. */
class VoiceTuningTest {

    /** The engine's own keyword score and trigger threshold, as the pinned library sets them. */
    private val engineBoost = 1.5f
    private val engineThreshold = 0.25f

    @Test
    fun `the low level writes the pair of a lower boost and a higher threshold`() {
        assertEquals("app: low pair", KeywordTuning(1.0f, 0.5f), VoiceTuning.tuningFor(VoiceSensitivity.LOW))
    }

    @Test
    fun `the high level writes the pair of a higher boost and a lower threshold`() {
        assertEquals("app: high pair", KeywordTuning(2.0f, 0.10f), VoiceTuning.tuningFor(VoiceSensitivity.HIGH))
    }

    @Test
    fun `the normal level writes no numbers`() {
        assertNull("app: normal level has a pair", VoiceTuning.tuningFor(VoiceSensitivity.NORMAL))
    }

    @Test
    fun `the low level is stricter and the high level looser than the engine defaults`() {
        val low = VoiceTuning.tuningFor(VoiceSensitivity.LOW)!!
        val high = VoiceTuning.tuningFor(VoiceSensitivity.HIGH)!!
        assertTrue("app: low boost is not below the engine default", low.boost < engineBoost)
        assertTrue("app: low threshold is not above the engine default", low.threshold > engineThreshold)
        assertTrue("app: high boost is not above the engine default", high.boost > engineBoost)
        assertTrue("app: high threshold is not below the engine default", high.threshold < engineThreshold)
    }

    @Test
    fun `every level renders keyword text that the token check accepts`() {
        val tokens = FixedPhrases.all().flatMap { it.tokens }.toSet()
        for (level in listOf(VoiceSensitivity.LOW, VoiceSensitivity.NORMAL, VoiceSensitivity.HIGH)) {
            val text = KeywordsFileText.render(FixedPhrases.all(VoiceTuning.tuningFor(level)))
            assertNull("app: a $level text is refused", KeywordsFileText.refusal(text, tokens))
        }
    }
}
