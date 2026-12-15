package dev.breaker.dictation.sync

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pin: the pull path never clears. PullApplier must hold no call that clears or prunes the
 * local store: the account-change clear belongs to the app's guard, never to a pull. Checked on the
 * source with comments blanked ([AdapterSource.code]); the control samples come first, so a check
 * that could not fire would fail before the real file is read.
 */
class PullApplierHasNoClearTest {

    private val banned = listOf("clearAll", "retainOnly", "allIds")

    private fun violations(source: String): List<String> =
        banned.filter { AdapterSource.code(source).contains(it) }

    @Test
    fun `the check reports a clear and a prune and passes a clean applier`() {
        assertEquals(listOf("clearAll"), violations("class A { fun run() { sink.clearAll() } }"))
        assertEquals(listOf("retainOnly"), violations("class A { fun run() { sink.retainOnly(keep) } }"))
        assertTrue(violations("class A { fun run() { sink.applyRemoteRow(row) } }").isEmpty())
        assertTrue("a comment is not a call", violations("class A { /* clearAll */ }").isEmpty())
    }

    @Test
    fun `PullApplier holds no clear and no prune`() {
        val file = File("src/main/kotlin/dev/breaker/dictation/sync/PullApplier.kt")
        check(file.isFile) { "android_sync: expected PullApplier.kt under src/main/kotlin/dev/breaker/dictation/sync" }
        assertEquals(emptyList<String>(), violations(file.readText()))
    }
}
