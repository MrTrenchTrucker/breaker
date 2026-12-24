package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the one line no JVM test can reach through the Android host: the tile host tells the keyboard tile to follow
 * the keyboard by the live Wake gesture setting. The behaviour is proven by `KeyboardOnlyTileTest`.
 */
internal class KeyboardOnlyWiringGateTest {

    private val host: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"
    private val line: String = "c.keyboardTile.follow = { wakeGate.tileFollowsKeyboard() }"

    private fun holds(text: String): Boolean =
        Regex("""\bc\s*\.\s*keyboardTile\s*\.\s*follow\s*=\s*\{\s*wakeGate\s*\.\s*tileFollowsKeyboard\s*\(\s*\)\s*\}""")
            .findAll(AppSourceFiles.strip(text).code).count() == 1

    @Test
    fun `the tile host hands the live setting to the keyboard tile`() {
        assertTrue("app: host/TileHost.kt does not tell the keyboard tile to follow the Wake gesture setting", holds(AppSourceFiles.mainFile(host)))
    }

    @Test
    fun `the rule fires when the line is gone, commented out or answers something else`() {
        val text = AppSourceFiles.mainFile(host)
        assertTrue("app: the samples lost their line", text.contains(line))
        for (edit in listOf("", "// $line\n", "c.keyboardTile.follow = { true }", "c.keyboardTile.follow = { wakeGate.mayShake() }")) {
            assertFalse("app: the rule must fire on '$edit'", holds(text.replace(line, edit)))
        }
    }
}
