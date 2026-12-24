package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two lines of the launcher's Home entry that tell Home what a sign-out clears, and that no JVM test can run. Each
 * must stand in the code of the entry exactly once, blanks aside; each edited sample must break its rule.
 */
internal class StoredAccountWiringGateTest {
    private val entry = "kotlin/dev/breaker/dictation/host/LauncherEntry.kt"

    /** [text] must stand in the entry once; each of [breaks] put in its place must break that. */
    private class Rule(val name: String, val text: String, vararg val breaks: String)

    private val rules: List<Rule> = listOf(
        Rule("HOME_KNOWS_THE_STORED_ACCOUNT",
            "accountStored = { app.sessionSync.accountStored() },",
            "accountStored = { false },", "accountStored = { app.compositionRoot.sessionLive.liveNow() },",
            "accountStored = { app.compositionRoot.addressedSession() != null },"),
        Rule("HOME_COUNTS_THE_TAKES_A_SIGN_OUT_DELETES",
            "unownedTakes = { app.sessionSync.unownedTakes() },",
            "unownedTakes = { null },", "unownedTakes = { app.sessionSync.waitingTakes() },"),
    )

    private fun codeOf(source: String): String = AppSourceFiles.strip(source).code.filterNot { it.isWhitespace() }

    private fun timesIn(source: String, rule: Rule): Int =
        codeOf(source).split(rule.text.filterNot { it.isWhitespace() }).size - 1

    @Test
    fun `both lines stand in the real entry once`() {
        for (rule in rules) {
            assertEquals("app: $entry breaks ${rule.name}", 1, timesIn(AppSourceFiles.mainFile(entry), rule))
        }
    }

    @Test
    fun `every edited sample breaks its rule`() {
        val source = AppSourceFiles.mainFile(entry)
        for (rule in rules) {
            assertTrue("app: the sample of ${rule.name} lost its text", source.contains(rule.text))
            for (change in rule.breaks) {
                assertEquals("app: ${rule.name} holds on '$change'", 0, timesIn(source.replace(rule.text, change), rule))
            }
        }
    }

    @Test
    fun `a line in a comment does not count`() {
        for (rule in rules) assertEquals(0, timesIn("// ${rule.text}\nclass A\n", rule))
    }
}
