package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wake log sink in the start file writes each wake trace only into the app's private files directory.
 * No external or shared storage name or path may appear in that file, and the sink must write into the
 * private directory. [SharedStorageScan] reads names outside comments and paths in the raw text, so the
 * file's documentation may use the words but not a shared-storage path. This is a source rule, because the
 * start needs an Application.
 */
class WakeLogSinkGateTest {

    private val startFile: String = "kotlin/dev/breaker/dictation/wiring/WakeStart.kt"

    private val code: String = AppSourceFiles.strip(AppSourceFiles.mainFile(startFile)).code

    @Test
    fun `the wake start names no external or shared storage`() {
        val found: List<String> = SharedStorageScan.found(AppSourceFiles.mainFile(startFile))
        assertEquals("app: the wake start names shared storage", emptyList<String>(), found)
    }

    @Test
    fun `the wake log is written only under the app private files directory`() {
        val sink = Regex(
            "writeLog\\s*=\\s*\\{\\s*name,\\s*text\\s*->\\s*File\\(app\\.filesDir,\\s*name\\)\\.writeText\\(text,\\s*Charsets\\.UTF_8\\)",
        )
        assertTrue("app: the wake log must be written to app.filesDir", sink.containsMatchIn(code))
    }
}
