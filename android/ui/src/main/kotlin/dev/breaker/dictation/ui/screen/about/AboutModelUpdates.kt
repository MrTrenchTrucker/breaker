package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent

/** Another copy of an installed model on the user's server: its size in megabytes and what the app says about its update now. */
internal data class AboutModelUpdate(val mb: Int, val line: String?)

/**
 * The model updates the app handed in: [speech] for the speech model in use, [phrases] for the voice phrases, each null
 * when there is nothing to update. [busy] says that a download runs.
 */
internal data class AboutModelUpdates(
    val speech: AboutModelUpdate? = null,
    val phrases: AboutModelUpdate? = null,
    val busy: Boolean = false,
) {
    /** Whether a tap that reports [action] may start an update now: only while its button is on the screen. */
    fun offers(action: String): Boolean = !busy && when (action) {
        AboutActions.UPDATE_MODEL -> speech != null
        AboutActions.UPDATE_PHRASES -> phrases != null
        else -> false
    }
}

/** What the setup card draws for [updates]: the speech model first, then the voice phrases. */
internal fun modelUpdateNodes(updates: AboutModelUpdates): List<Node> =
    updateNodes(AboutNodeIds.MODEL_UPDATE, updates.speech, AboutActions.UPDATE_MODEL, updates) { AboutTexts.modelUpdate(it) } +
        updateNodes(AboutNodeIds.PHRASES_UPDATE, updates.phrases, AboutActions.UPDATE_PHRASES, updates) { AboutTexts.phrasesUpdate(it) }

/** The sentence of one update, its button while it may be tapped, and the app's own line under them. */
private fun updateNodes(id: String, update: AboutModelUpdate?, action: String, updates: AboutModelUpdates, sentence: (Int) -> String): List<Node> =
    buildList {
        if (update == null) return@buildList
        add(mutedLabel(id, sentence(update.mb)))
        if (updates.offers(action)) {
            add(
                Action(
                    AboutNodeIds.updateButton(id), AboutTexts.UPDATE_MODEL, emphasis = Emphasis.SECONDARY,
                    intent = ScreenIntent.About(action), kit = KitLook.OUTLINED,
                ),
            )
        }
        update.line?.let { add(mutedLabel(AboutNodeIds.updateLine(id), it)) }
    }
