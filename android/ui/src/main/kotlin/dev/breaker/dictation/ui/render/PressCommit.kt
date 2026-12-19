package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.settings.SERVER_ROW_KEYS
import dev.breaker.dictation.ui.screen.settings.ServerAddressEntry

/** A text entry, reduced to what a press and a rebuild read: its key, the text typed and the text the screen stores for it. */
internal data class FocusedText(val key: String, val typed: String, val stored: String)

/** The view side, reduced to the calls the commit and the carry make, so the logic runs on the JVM. */
internal interface PressPort {
    /** The entry that has focus, or null when no text entry has focus. */
    fun focused(): FocusedText?

    /** Every text entry whose typed text is not the stored text, focused or not. */
    fun unsaved(): List<FocusedText>

    /** The text the screen stores for the row of [key], or an empty text when no row has that key. */
    fun storedText(key: String): String

    /** Hands an intent to the screen the way a press does. */
    fun send(intent: ScreenIntent)

    /** Puts [text] back into the entry of [key] after a rebuild, and takes the focus when [focus] is set. */
    fun putBack(key: String, text: String, focus: Boolean)
}

/**
 * The press commit and the rebuild carry of the settings screen. Before an action press, the focused text is saved through
 * the intent Done sends; a refused save stops the press, so the typed text stays where it is. Around a rebuild, every unsaved
 * text is carried back into the row it belongs to: a row that a Remove or a Move shifts is followed to its new index, and the
 * text of a removed row is dropped.
 */
internal class PressCommit(private val port: PressPort) {
    private var carried: List<Carried> = emptyList()
    private var pending: ScreenIntent? = null

    private class Carried(val key: String, val typed: String, val startedFrom: String, val focus: Boolean)

    /**
     * True when the press may go on. The focused text is saved first. A save that removes an address stops the press:
     * the rows below it have moved, so the screen shows the rows as they stand and the person presses again. A save that
     * keeps or adds a row moves no earlier row, so the press goes on. The intent is kept for the rebuild it causes.
     */
    fun beforePress(intent: ScreenIntent): Boolean {
        pending = null
        val focused = port.focused()
        if (intent !is ScreenIntent.AddServerAddress && intent !is ScreenIntent.SetSetting && focused != null && focused.typed != focused.stored) {
            val before = storedRows()
            port.send(ScreenIntent.SetSetting(focused.key, focused.typed))
            val removed = storedRows() < before
            // A removal is not a refusal: a blank save deletes the address and the row below takes its key.
            if (!removed && focused.key in SERVER_ROW_KEYS && ServerAddressEntry.accepted(focused.typed) != port.storedText(focused.key)) return false
            if (removed) return false
        }
        pending = intent
        return true
    }

    /** Before the rebuild: every unsaved text, each with the key of the row it sits in after the pending intent. */
    fun beforeRebuild() {
        val focusKey = port.focused()?.key
        val list = port.unsaved().mapNotNull { e ->
            carryKey(e.key, pending)?.let { Carried(it, e.typed, e.stored, e.key == focusKey) }
        }
        if (list.isNotEmpty()) carried = list
    }

    /** After the rebuild: each carried text goes back once, and only when its row holds the text it started from. */
    fun afterRebuild() {
        pending = null
        val back = carried
        carried = emptyList()
        for (c in back) {
            if (port.storedText(c.key) == c.startedFrom) port.putBack(c.key, c.typed, c.focus)
        }
    }

    /**
     * The key a row has after [intent], as the store has it when the press runs; null when the row goes.
     * A row that the store does not change keeps its key: a Remove of the only stored address, and a Move that
     * does not swap two stored addresses.
     */
    private fun carryKey(key: String, intent: ScreenIntent?): String? {
        val i = SERVER_ROW_KEYS.indexOf(key)
        if (i < 0) return key
        return when (intent) {
            is ScreenIntent.RemoveServerAddress -> {
                if (storedAt(intent.index) && storedRows() <= 1) return key
                val to = when {
                    i == intent.index -> return null
                    i > intent.index -> i - 1
                    else -> i
                }
                SERVER_ROW_KEYS.getOrNull(to)
            }
            is ScreenIntent.MoveServerAddressUp -> moved(key, i, intent.index, intent.index - 1)
            is ScreenIntent.MoveServerAddressDown -> moved(key, i, intent.index, intent.index + 1)
            else -> key
        }
    }

    /** The key after a swap of the rows [from] and [to]: the store swaps two stored addresses only. */
    private fun moved(key: String, i: Int, from: Int, to: Int): String? {
        if (!(storedAt(from) && storedAt(to))) return key
        return SERVER_ROW_KEYS.getOrNull(
            when (i) {
                from -> to
                to -> from
                else -> i
            },
        )
    }

    /** True when the store holds an address for row [index]. */
    private fun storedAt(index: Int): Boolean = SERVER_ROW_KEYS.getOrNull(index)?.let { port.storedText(it).isNotEmpty() } ?: false

    /** The number of addresses the store holds. */
    private fun storedRows(): Int = SERVER_ROW_KEYS.indices.count { storedAt(it) }
}
