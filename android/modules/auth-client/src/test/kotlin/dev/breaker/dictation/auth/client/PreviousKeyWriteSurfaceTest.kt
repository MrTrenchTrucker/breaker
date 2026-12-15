package dev.breaker.dictation.auth.client

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production surface that writes the previous slot. One port, one
 * implementation and exactly three call sites, and a fourth writer must make this fail rather
 * than quietly ship a fifth place where a destructive decision is taken. The scan reads the main
 * sources only: test source sets are full of overrides, and a scan that counted them would fail on
 * the fakes this module needs.
 *
 * The three pinned call sites are named, not just counted, so a new writer that happens to keep
 * the count at three by deleting one is caught too.
 */
class PreviousKeyWriteSurfaceTest {
    private val clientFolder = "src/main/kotlin/dev/breaker/dictation/auth/client/"
    private val writeCall = Regex("""(?m)^\s*(?:[\w.]+\s*\.\s*)?saveKeys\s*\(""")

    /** The whole main source set of the auth-client module, read once. */
    private fun mainSources(): List<Pair<String, String>> {
        val root = File("src/main/kotlin")
        assertTrue("the main source folder must exist to be scanned", root.isDirectory)
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { file ->
            file.relativeTo(root).path.replace('\\', '/') to file.readText()
        }.toList()
    }

    @Test
    fun `exactly three production call sites write account keys, one each`() {
        val sites = mainSources().filter { (_, text) -> writeCall.containsMatchIn(text) }
            .map { (path, text) ->
                path.substringAfterLast('/').removeSuffix(".kt") to writeCall.findAll(text).count()
            }
            .filter { (_, count) -> count > 0 }
        assertEquals(
            listOf("AccountKeyFlow" to 1, "HandoffFinish" to 1, "ServerAuthServiceOps" to 1),
            sites.sortedBy { it.first },
        )
    }

    @Test
    fun `the planted third writer would be found`() {
        val planted = "class Third {\n    fun write() {\n        vault.saveKeys(keys, 3)\n    }\n}\n"
        assertEquals(1, writeCall.findAll(planted).count())
        val missing = "class NoWriter {\n    fun read() = vault.readKeys()\n}\n"
        assertTrue("a read is not a write", writeCall.findAll(missing).count() == 0)
    }
}