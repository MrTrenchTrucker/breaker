package dev.breaker.server.training

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structural rules no behaviour test can see: no printing, no locks or sleeps (AGENTS.md section 6),
 * no wall clock read in the store or worker, no exception text reaching a body or a log (F32),
 * Ktor only under http/, and the one logger only in the worker. Each rule has a control showing
 * the scan can find what it looks for.
 */
class SourceScanTest {
    private val root = File("src/main/kotlin/dev/breaker/server/training")

    private fun sources(): List<Pair<String, String>> {
        assertTrue("the source folder must exist: ${root.absolutePath}", root.isDirectory)
        val files = root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
        assertTrue("expected the module's sources, found ${files.size}", files.size >= 10)
        return files.map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
    }

    private fun hits(sources: List<Pair<String, String>>, tokens: List<String>, where: (String) -> Boolean = { true }) =
        sources.filter { where(it.first) }.flatMap { (path, text) -> tokens.filter { text.contains(it) }.map { "$path: $it" } }

    private val forbidden = listOf(
        "println(", "System.out", "System.err", "printStackTrace", "Thread.sleep", "synchronized",
        "CountDownLatch", "System.currentTimeMillis", "Instant.now(", ".message", ".localizedMessage",
        "dev.breaker.server.whisper", "dev.breaker.server.syncapi", "SELECT *",
    )

    @Test
    fun no_forbidden_token_anywhere() {
        assertEquals(emptyList<String>(), hits(sources(), forbidden))
    }

    @Test
    fun ktor_only_under_http() {
        assertEquals(emptyList<String>(), hits(sources(), listOf("io.ktor")) { !it.startsWith("http/") })
    }

    @Test
    fun the_logger_only_in_the_worker() {
        assertEquals(emptyList<String>(), hits(sources(), listOf("Logger")) { it != "worker/TrainingWorker.kt" })
    }

    @Test
    fun the_one_raw_thread_is_the_jvm_shutdown_hook() {
        val threads = hits(sources(), listOf("Thread {", "Thread("))
        assertEquals(listOf("http/TrainingApi.kt: Thread {"), threads)
    }

    @Test
    fun the_scan_can_see_what_it_forbids() {
        val planted = listOf("x.kt" to "fun f() { println(\"a\"); Thread.sleep(1) }", "store/y.kt" to "import io.ktor.http.HttpStatusCode")
        assertEquals(listOf("x.kt: println(", "x.kt: Thread.sleep"), hits(planted, forbidden))
        assertEquals(listOf("store/y.kt: io.ktor"), hits(planted, listOf("io.ktor")) { !it.startsWith("http/") })
    }
}
