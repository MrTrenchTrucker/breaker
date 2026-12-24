package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/*
 * The Home view asks on every drawing whether an account is stored and how many takes a sign-out deletes. No JVM test
 * can build the view, so the rules read its source and the entry's with comments and literal text removed. Each rule
 * holds on the real file and fires alone on an edited copy, and an edit fails by name when its text is not there
 * exactly once.
 */

private const val HOST_FILE = "render/HomeHostView.kt"
private const val ENTRY_FILE = "HomeEntry.kt"

private const val STORED_NOT_READ = "the stored account is not read on a drawing"
private const val UNOWNED_NOT_READ = "the takes a sign-out deletes are not read on a drawing"
private const val HOST_ORDER = "the host does not take the two answers before the server address"
private const val ENTRY_ORDER = "the entry does not take the two answers between the sign-out and the server address"
private const val ENTRY_HANDS_ON = "the entry does not hand the two answers on in order"

/** The parts the host must hold, each with the problem its absence is reported as. */
private val HOST_PARTS = listOf(
    "accountStored=accountStored()," to STORED_NOT_READ,
    "unownedTakes=unownedTakes()," to UNOWNED_NOT_READ,
    "privatevalaccountStored:()->Boolean,privatevalunownedTakes:()->Int?,privatevalserverAddress:()->String," to HOST_ORDER,
)

/** The parts the entry must hold, each with the problem its absence is reported as. */
private val ENTRY_PARTS = listOf(
    "onSignOut:()->Unit,accountStored:()->Boolean,unownedTakes:()->Int?,serverAddress:()->String," to ENTRY_ORDER,
    "usableHeightDp,accountStored,unownedTakes,serverAddress," to ENTRY_HANDS_ON,
)

private fun problemsIn(text: String, parts: List<Pair<String, String>>): List<String> {
    val code = withoutCommentsAndStrings(text).replace(Regex("""\s+"""), "")
    return parts.filterNot { (part, _) -> code.contains(part) }.map { (_, problem) -> problem }
}

/** [text] with [from] replaced by [new]; fails by name when [from] is not exactly once in [text]. */
private fun replaceOnce(text: String, from: String, new: String): String {
    assertEquals("ui: home stored: the text to change must be in the source exactly once: $from", 1, Regex(Regex.escape(from)).findAll(text).count())
    return text.replace(from, new)
}

/** The Home view's reading of the stored account, pinned as text. */
class HomeHostStoredSessionGateTest {
    private val host = mainSourceOf(HOST_FILE)
    private val entry = mainSourceOf(ENTRY_FILE)

    private fun assertHostFires(from: String, new: String, problem: String) =
        assertEquals("ui: home stored: the host with '$new'", listOf(problem), problemsIn(replaceOnce(host, from, new), HOST_PARTS))

    private fun assertEntryFires(from: String, new: String, problem: String) =
        assertEquals("ui: home stored: the entry with '$new'", listOf(problem), problemsIn(replaceOnce(entry, from, new), ENTRY_PARTS))

    @Test
    fun `the real host and the real entry hold every rule`() {
        assertEquals("ui: home stored: the real host", emptyList<String>(), problemsIn(host, HOST_PARTS))
        assertEquals("ui: home stored: the real entry", emptyList<String>(), problemsIn(entry, ENTRY_PARTS))
    }

    @Test
    fun `an answer that is not read on a drawing is reported`() {
        assertHostFires("accountStored = accountStored(),", "accountStored = sessionLive(),", STORED_NOT_READ)
        assertHostFires("unownedTakes = unownedTakes(),", "unownedTakes = waitingTakes(),", UNOWNED_NOT_READ)
    }

    @Test
    fun `a host that takes the answers in another order is reported`() {
        assertHostFires(
            "    private val accountStored: () -> Boolean,\n    private val unownedTakes: () -> Int?,\n",
            "    private val unownedTakes: () -> Int?,\n    private val accountStored: () -> Boolean,\n",
            HOST_ORDER,
        )
    }

    @Test
    fun `an entry that moves an answer or hands on another is reported`() {
        assertEntryFires(
            "    accountStored: () -> Boolean,\n    unownedTakes: () -> Int?,\n",
            "    unownedTakes: () -> Int?,\n    accountStored: () -> Boolean,\n",
            ENTRY_ORDER,
        )
        assertEntryFires("        accountStored,\n        unownedTakes,\n", "        sessionLive,\n        unownedTakes,\n", ENTRY_HANDS_ON)
        assertEntryFires("        accountStored,\n        unownedTakes,\n", "        accountStored,\n        waitingTakes,\n", ENTRY_HANDS_ON)
    }
}
