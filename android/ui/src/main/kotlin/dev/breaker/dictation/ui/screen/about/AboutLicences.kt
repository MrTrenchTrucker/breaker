package dev.breaker.dictation.ui.screen.about

import dev.breaker.shared.infopages.AboutLayout

/** The folder of the app's assets that holds the licence texts. */
internal const val NOTICES_FOLDER = "notices"

/** The most characters of a licence text that one label holds. */
internal const val LICENCE_PIECE = 4_000

/**
 * What of the licence list is on the screen: [open] says the list is shown, [shown] names the one file whose
 * [text] stands under its row. The rows themselves are [AboutLayout.LICENSES].
 */
internal data class AboutLicences(
    val open: Boolean = false,
    val shown: String? = null,
    val text: String? = null,
)

/**
 * The licences after a tap that reports [action], or null when [action] is not a tap on the licences button
 * or on the row of a listed file. The button opens and closes the list. A row shows its file's text under
 * itself, and a second tap hides it; one file is open at a time. [read] answers null for a file that cannot
 * be read, and the sentence that says so stands in place of its text.
 */
internal fun toggled(licences: AboutLicences, action: String, read: (String) -> String?): AboutLicences? {
    if (action == AboutActions.LICENCES) {
        return if (licences.open) AboutLicences() else licences.copy(open = true)
    }
    val file = AboutLayout.LICENSES.firstOrNull { AboutActions.licence(it.file) == action }?.file ?: return null
    return if (licences.shown == file) {
        licences.copy(shown = null, text = null)
    } else {
        licences.copy(shown = file, text = read(file) ?: AboutLayout.LICENSE_UNREADABLE)
    }
}

/**
 * [text] in pieces of at most [limit] characters, to be drawn one under the other. A cut takes the place of a line end,
 * which is in neither piece; only a line longer than [limit] is cut inside. A short text is one piece.
 */
internal fun licencePieces(text: String, limit: Int = LICENCE_PIECE): List<String> = buildList {
    var from = 0
    while (text.length - from > limit) {
        val lineEnd = text.lastIndexOf('\n', from + limit)
        if (lineEnd >= from) {
            add(text.substring(from, lineEnd))
            from = lineEnd + 1
        } else {
            add(text.substring(from, from + limit))
            from += limit
        }
    }
    add(text.substring(from))
}
