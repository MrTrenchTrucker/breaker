package dev.breaker.dictation.wiring

/**
 * What a tap on a tile that shows a failed take does when the audio of that take is kept: it asks the
 * record gate first. A gate that refuses is answered with its sentence, and the audio stays kept; a gate
 * that allows runs [retry]. With nothing kept the tap is not used, so the caller does what it always did.
 * Returns true when the tap was used.
 */
internal fun retryTapUsed(kept: Boolean, refusal: () -> String?, say: (String) -> Unit, retry: () -> Unit): Boolean {
    if (!kept) return false
    val refused: String? = refusal()
    if (refused != null) say(refused) else retry()
    return true
}
