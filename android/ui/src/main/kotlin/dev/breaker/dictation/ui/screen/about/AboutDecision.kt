package dev.breaker.dictation.ui.screen.about

/**
 * What the About screen shows for a state: the rows that may be tapped, and one status sentence.
 *
 * [rows] is a subset of [AboutActions]; [sentence] is null when there is nothing to say. Which
 * sentence wins is a fixed order, not an accident of which flag is set: an install in progress
 * says so before a check does, a failure before an offer, an offer before "up to date".
 */
internal data class AboutDecision(
    val rows: Set<String>,
    val sentence: String?,
)

/**
 * Decides the rows and the sentence for [state].
 *
 * For an admin the check row is always offered, and the install row while an update is available
 * and the app can install it. For a non-admin the install row is offered while an update is
 * available and the app can install it (no check row). The sentence is the first of these that
 * applies, in this order: installing, checking, refused, failed, update available, up to date.
 * For non-admin the checking and up to date sentences are never shown.
 */
internal fun decideAbout(state: AboutState): AboutDecision {
    val rows = buildSet {
        if (state.admin) add(AboutActions.CHECK)
        if (state.updateAvailable && state.installReady) add(AboutActions.INSTALL)
    }
    val sentence = when {
        state.installing -> AboutTexts.INSTALLING
        state.admin && state.checking -> AboutTexts.CHECKING
        state.installRefused -> AboutTexts.REFUSED
        state.failed -> AboutTexts.FAILED
        state.updateAvailable -> AboutTexts.OFFERED
        state.admin && state.upToDate -> AboutTexts.UP_TO_DATE
        else -> null
    }
    return AboutDecision(rows, sentence)
}