package dev.breaker.dictation.ui.screen.about

/** The folder of the app's assets that holds the licence texts. */
internal const val NOTICES_FOLDER = "notices"

/** The two files that stand first in the list. */
private val FIRST_NAMES = listOf("NOTICE", "LICENSE")

/**
 * The licence files the app ships and what of them is on the screen: [names] are paths below the notices
 * folder, [open] says the list is shown, [shown] names the one file whose [text] stands under its row.
 */
internal data class AboutLicences(
    val names: List<String>,
    val open: Boolean = false,
    val shown: String? = null,
    val text: String? = null,
)

/**
 * The licence files below the notices folder, with one level of folders: NOTICE and LICENSE first, then the
 * rest sorted. [list] answers the names in a folder, and nothing for a file.
 */
internal fun noticeNames(list: (String) -> List<String>): List<String> {
    val all = list(NOTICES_FOLDER).flatMap { entry ->
        val below = list("$NOTICES_FOLDER/$entry")
        if (below.isEmpty()) listOf(entry) else below.map { "$entry/$it" }
    }
    val first = FIRST_NAMES.filter { it in all }
    return first + (all - first.toSet()).sorted()
}

/**
 * The licences after a tap that reports [action], or null when [action] is not a tap on the licences button
 * or on the row of a listed file. The button opens and closes the list. A row shows its file's text under
 * itself, and a second tap hides it; one file is open at a time. [read] answers null for a file that cannot
 * be read, and the sentence that says so stands in place of its text.
 */
internal fun toggled(licences: AboutLicences, action: String, read: (String) -> String?): AboutLicences? {
    if (action == AboutActions.LICENCES) {
        return if (licences.open) licences.copy(open = false, shown = null, text = null) else licences.copy(open = true)
    }
    val name = licences.names.firstOrNull { AboutActions.licence(it) == action } ?: return null
    return if (licences.shown == name) {
        licences.copy(shown = null, text = null)
    } else {
        licences.copy(shown = name, text = read(name) ?: AboutTexts.LICENCE_UNREADABLE)
    }
}
