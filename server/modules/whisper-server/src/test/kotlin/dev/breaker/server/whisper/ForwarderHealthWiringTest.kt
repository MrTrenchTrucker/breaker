package dev.breaker.server.whisper

import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.worker.ForwarderHealthState
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The forwarder check on its way from main() to GET /health/forwarder. The builder half is a behaviour test
 * on the api it returns. main() is not reachable from a behaviour test, so its half is read from the source
 * with the comments taken out, and a control runs the same rule on samples that break it.
 */
internal class ForwarderHealthWiringTest {

    private val opened = ArrayList<AutoCloseable>()

    @After
    fun closeStores() {
        opened.forEach { it.close() }
    }

    private fun openStore(): JobStore {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    private fun config(): WhisperConfig = WhisperConfig(
        bindAddress = "bind.example",
        port = 8080,
        databasePath = "unused.db",
        forwarderBaseUrl = "http://forwarder.example",
        syncApiBaseUrl = "https://sync.example",
        syncApiServiceKey = "svc-key",
    )

    /** The text without line comments and block comments; block comments may be nested, as Kotlin allows. */
    private fun withoutComments(source: String): String {
        val code = StringBuilder()
        var depth = 0
        var at = 0
        while (at < source.length) {
            if (source.startsWith("/*", at)) {
                depth += 1
                at += 2
            } else if (depth > 0) {
                val closes = source.startsWith("*/", at)
                depth -= if (closes) 1 else 0
                at += if (closes) 2 else 1
            } else if (source.startsWith("//", at)) {
                val lineEnd = source.indexOf('\n', at)
                at = if (lineEnd < 0) source.length else lineEnd
            } else {
                code.append(source[at])
                at += 1
            }
        }
        return code.toString()
    }

    /** The wiring defects of the main() in [source]; empty when the forwarder's own check reaches the api. */
    private fun mainDefects(source: String): List<String> {
        val code = withoutComments(source)
        val start = code.indexOf("fun main()")
        if (start < 0) {
            return listOf(NO_MAIN)
        }
        val main = code.substring(start).substringBefore("\n}")
        val forwarder = FORWARDER.find(main)
        val check = CHECK.find(main)
        val handed = HANDED.find(main)
        val defects = ArrayList<String>()
        if (forwarder == null || check == null || check.groupValues[2] != forwarder.groupValues[1]) {
            defects.add(OTHER_CONFIG)
        }
        if (check == null || handed == null || handed.groupValues[1] != check.groupValues[1]) {
            defects.add(NOT_HANDED)
        }
        return defects
    }

    @Test
    fun `the built api answers with the word of the given check and asks it once per request`() {
        var asked = 0
        val api = buildTranscriptionApi(
            openStore(),
            {},
            config(),
            { 0L },
            forwarderHealth = {
                asked += 1
                ForwarderHealthState.KEY_REFUSED
            },
        )
        testApplication {
            application { api.install(this) }
            repeat(2) { index ->
                val response = client.get("/health/forwarder")
                assertEquals("the builder must pass the check on to the route", HttpStatusCode.OK, response.status)
                assertEquals("""{"forwarder":"key_refused"}""", response.bodyAsText())
                assertEquals("each request must ask the check once", index + 1, asked)
            }
        }
    }

    @Test
    fun `the api built without a check answers 404`() {
        val api = buildTranscriptionApi(openStore(), {}, config(), { 0L })
        testApplication {
            application { api.install(this) }
            assertEquals(HttpStatusCode.NotFound, client.get("/health/forwarder").status)
        }
    }

    @Test
    fun `main hands the api a check made from the downstream config of the forwarder`() {
        val source = File("src/main/kotlin/dev/breaker/server/whisper/WhisperServer.kt")
        assertTrue("whisper-server: WhisperServer.kt must exist: ${source.absolutePath}", source.isFile)
        assertEquals("whisper-server: main() wiring defects", emptyList<String>(), mainDefects(source.readText()))
    }

    @Test
    fun `the main rule reports each broken wiring and a comment does not satisfy it`() {
        assertEquals("whisper-server: the sample must pass", emptyList<String>(), mainDefects(SAMPLE))

        val argument = "forwarderHealth = { healthCheck.check() }"
        assertDefect(NOT_HANDED, ", $argument", "")
        assertDefect(NOT_HANDED, ", $argument)", ")\n    other($argument)")
        assertDefect(NOT_HANDED, argument, "/* /* nested */ $argument */")
        assertDefect(NOT_HANDED, argument, "// $argument\n    ")
        assertDefect(NOT_HANDED, "healthCheck.check()", "ForwarderHealthState.NOT_REACHABLE")
        assertDefect(NOT_HANDED, "healthCheck.check()", "otherCheck.check()")
        assertDefect(OTHER_CONFIG, "ForwarderHealthCheck(downstream)", "ForwarderHealthCheck(other)")
        assertDefect(NO_MAIN, "fun main()", "fun other()")
    }

    /** Puts [broken] in place of [present] in the sample and expects exactly [defect]. */
    private fun assertDefect(defect: String, present: String, broken: String) {
        assertTrue("whisper-server: the sample must hold '$present'", SAMPLE.contains(present))
        assertEquals("whisper-server: '$broken' in place of '$present'", listOf(defect), mainDefects(SAMPLE.replace(present, broken)))
    }

    private companion object {
        const val NO_MAIN = "WhisperServer.kt must define fun main()"
        const val OTHER_CONFIG = "main() must make ForwarderHealthCheck from the config HttpTranscriptionForwarder gets"
        const val NOT_HANDED = "main() must pass forwarderHealth = { <that check>.check() } to buildTranscriptionApi"

        val FORWARDER = Regex("""\bHttpTranscriptionForwarder\(\s*(\w+)\s*\)""")
        val CHECK = Regex("""\bval\s+(\w+)\s*=\s*ForwarderHealthCheck\(\s*(\w+)\s*\)""")

        // Matches one level of calls in the arguments before forwarderHealth; a lone parenthesis never matches,
        // so the match cannot leave the call.
        val HANDED = Regex(
            """\bbuildTranscriptionApi\((?:[^()]|\([^()]*\))*?\bforwarderHealth\s*=\s*\{\s*(\w+)\.check\(\)\s*\}""",
        )

        val SAMPLE = """
            fun main() {
                val downstream = DownstreamConfig(baseUrl = config.forwarderBaseUrl)
                val forwarder = HttpTranscriptionForwarder(downstream)
                val healthCheck = ForwarderHealthCheck(downstream)
                val api = buildTranscriptionApi(store, worker::wake, config, forwarderHealth = { healthCheck.check() })
            }
        """.trimIndent()
    }
}
