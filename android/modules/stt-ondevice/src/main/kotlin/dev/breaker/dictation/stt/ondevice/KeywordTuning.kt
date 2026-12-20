package dev.breaker.dictation.stt.ondevice

/**
 * The boost and the trigger threshold written after every keyword of the keywords file.
 *
 * [FixedPhrases.all] writes the pair on each of its lines. The range checks are the ones of [KeywordsFileText]:
 * the boost is 0 to 100 and the threshold is 0 to 1, and a value out of range is refused when the text is rendered.
 *
 * @property boost the boosting score of each keyword line.
 * @property threshold the trigger threshold of each keyword line.
 */
data class KeywordTuning(val boost: Float, val threshold: Float)
