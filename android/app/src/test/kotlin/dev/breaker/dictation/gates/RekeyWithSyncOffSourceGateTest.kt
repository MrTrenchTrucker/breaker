package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the joints of the rekey finish that no JVM behaviour test reaches: the app gives every finish its own
 * re-seal pass and runs the finish at app start, both with sync on or off, and the pass building does not read
 * the sync decision. Each control edits a copy of the source and requires the pin to miss in that copy.
 */
internal class RekeyWithSyncOffSourceGateTest {

    private val appCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerApp.kt")).code
    private val passCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/SealedSyncWiring.kt")).code

    private val passPin: String =
        "it.rekey.newPass = { dev.breaker.dictation.wiring.resealPass(it) { id -> syncService.isQueued(id) } }"
    private val startPin: String =
        "if (syncOn) syncWorker.onStart()\n        dev.breaker.dictation.wiring.finishRekeyAtStart(clearMarkers, " +
            "OneShotBackground()) { compositionRoot.rekey.finish() }"

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    /** The code of the pass building: from the first resealPass function to the end of the file. */
    private fun passBuilding(code: String): String {
        val at = code.indexOf("fun resealPass(")
        assertTrue("app: the pass building is missing", at >= 0)
        return code.substring(at)
    }

    private fun readsSyncDecision(code: String): Boolean = Regex("""\bsync(On|Allowed)\b""").containsMatchIn(code)

    @Test
    fun `the app gives every finish its own pass exactly once`() {
        assertEquals("app: the pass line must appear exactly once", 1, occurrences(appCode, passPin))
    }

    @Test
    fun `the app runs the finish at start outside the sync condition exactly once`() {
        assertEquals("app: the start finish line must appear exactly once", 1, occurrences(appCode, startPin))
    }

    @Test
    fun `the pass building does not read the sync decision`() {
        assertFalse("app: the pass must not depend on sync", readsSyncDecision(passBuilding(passCode)))
    }

    @Test
    fun `a copy with the pass under the sync condition reports the pin missing`() {
        val broken = appCode.replace(passPin, "it.rekey.newPass = { if (syncOn) null else null }")
        assertEquals("app: the copy must report the pass pin missing", 0, occurrences(broken, passPin))
    }

    @Test
    fun `a copy with the start finish inside the sync condition reports the pin missing`() {
        val broken = appCode.replace("syncWorker.onStart()\n", "{ syncWorker.onStart()\n")
        assertEquals("app: the copy must report the start pin missing", 0, occurrences(broken, startPin))
    }

    @Test
    fun `a copy of the pass building that reads the sync decision is seen`() {
        val broken = passCode.replace("val session = addressedSession()", "if (!syncOn) return null\n    val session = addressedSession()")
        assertTrue("app: the copy that reads the sync decision must be seen", readsSyncDecision(passBuilding(broken)))
    }
}
