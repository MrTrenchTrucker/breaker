package dev.breaker.dictation.ui.screen.firstrun

import dev.breaker.dictation.ui.screen.onboarding.FirstRunModel

/*
 * The line on the model download page that says where the speech model comes from.
 *
 * The app writes that line and answers it for a model's id. This class only knows which model to ask for: the one
 * whose button was pressed. A page that was built again while a download runs was never pressed, so there the line
 * stands only when it can be meant for one model alone.
 */

/** Asks the app for the source line of the model that downloads. Call it from the main thread only. */
internal class FirstRunSource {
    /** The app's answer for a model's id, null before that model's source is known; no line until the app gives it. */
    var reader: (String) -> String? = { null }

    private var pressedId: String? = null

    /** Records that the button of the model [id] was pressed. */
    fun pressed(id: String) {
        pressedId = id
    }

    /** The line for a page that offers [models], exactly as the app gives it, or null for no line. */
    fun lineFor(models: List<FirstRunModel>): String? {
        val pressed = pressedId
        val line = if (pressed != null) reader(pressed) else models.mapNotNull { reader(it.id) }.distinct().singleOrNull()
        return line?.takeIf { it.isNotBlank() }
    }
}
