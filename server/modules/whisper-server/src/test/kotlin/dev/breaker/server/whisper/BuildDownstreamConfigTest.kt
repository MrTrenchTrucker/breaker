package dev.breaker.server.whisper

import dev.breaker.server.whisper.config.WhisperConfig
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The transcription service settings on their way from the configuration to the forwarder. The builder half
 * is checked on the value it returns. main() is not reachable from a behaviour test, so its half is read from
 * the source with the comments taken out, and a control runs the same rule on samples that break it.
 */
internal class BuildDownstreamConfigTest {

    private fun config(forwardTimeoutSeconds: Int, wordTimestamps: Boolean): WhisperConfig = WhisperConfig(
        bindAddress = "bind.example",
        port = 8080,
        databasePath = "unused.db",
        forwarderBaseUrl = "http://forwarder.example:9000",
        wordTimestamps = wordTimestamps,
        forwardTimeoutSeconds = forwardTimeoutSeconds,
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

    /** The wiring defects of the main() in [source]; empty when the forwarder gets what the builder made. */
    private fun mainDefects(source: String): List<String> {
        val code = withoutComments(source)
        val start = code.indexOf("fun main()")
        if (start < 0) {
            return listOf(NO_MAIN)
        }
        val main = code.substring(start).substringBefore("\n}")
        val built = BUILT.find(main)
        val forwarder = FORWARDER.find(main)
        val defects = ArrayList<String>()
        if (built == null || forwarder == null || built.groupValues[1] != forwarder.groupValues[1]) {
            defects.add(NOT_BUILT)
        }
        if (DIRECT.containsMatchIn(main)) {
            defects.add(MADE_IN_MAIN)
        }
        return defects
    }

    @Test
    fun `the configured forward timeout becomes the request timeout`() {
        val downstream = buildDownstreamConfig(config(forwardTimeoutSeconds = 77, wordTimestamps = false))

        assertEquals("whisper-server: the request timeout must be the configured one", Duration.ofSeconds(77), downstream.requestTimeout)
    }

    @Test
    fun `the base url and the word flag are handed on`() {
        for (flag in listOf(true, false)) {
            val downstream = buildDownstreamConfig(config(forwardTimeoutSeconds = 77, wordTimestamps = flag))

            assertEquals("whisper-server: the base URL must be the configured one", "http://forwarder.example:9000", downstream.baseUrl)
            assertEquals("whisper-server: the word flag must be the configured one", flag, downstream.wordTimestamps)
        }
    }

    @Test
    fun `main gives the forwarder the config the builder made`() {
        val source = File("src/main/kotlin/dev/breaker/server/whisper/WhisperServer.kt")
        assertTrue("whisper-server: WhisperServer.kt must exist: ${source.absolutePath}", source.isFile)
        assertEquals("whisper-server: main() wiring defects", emptyList<String>(), mainDefects(source.readText()))
    }

    @Test
    fun `the main rule reports each broken wiring and a comment does not satisfy it`() {
        assertEquals("whisper-server: the sample must pass", emptyList<String>(), mainDefects(SAMPLE))

        val call = "buildDownstreamConfig(config)"
        assertDefects(listOf(NOT_BUILT, MADE_IN_MAIN), call, "DownstreamConfig(baseUrl = config.forwarderBaseUrl)")
        assertDefects(listOf(NOT_BUILT, MADE_IN_MAIN), call, "DownstreamConfig(\"x\") // $call")
        assertDefects(listOf(NOT_BUILT), call, "other /* $call */")
        assertDefects(listOf(NOT_BUILT), "HttpTranscriptionForwarder(downstream)", "HttpTranscriptionForwarder(other)")
        assertDefects(listOf(NO_MAIN), "fun main()", "fun other()")
    }

    /** Puts [broken] in place of [present] in the sample and expects exactly [defects]. */
    private fun assertDefects(defects: List<String>, present: String, broken: String) {
        assertTrue("whisper-server: the sample must hold '$present'", SAMPLE.contains(present))
        assertEquals("whisper-server: '$broken' in place of '$present'", defects, mainDefects(SAMPLE.replace(present, broken)))
    }

    private companion object {
        const val NO_MAIN = "WhisperServer.kt must define fun main()"
        const val NOT_BUILT = "main() must give HttpTranscriptionForwarder the value of buildDownstreamConfig(config)"
        const val MADE_IN_MAIN = "main() must not make a DownstreamConfig itself"

        val BUILT = Regex("""\bval\s+(\w+)\s*=\s*buildDownstreamConfig\(\s*config\s*\)""")
        val FORWARDER = Regex("""\bHttpTranscriptionForwarder\(\s*(\w+)\s*\)""")
        val DIRECT = Regex("""\bDownstreamConfig\(""")

        val SAMPLE = """
            fun main() {
                val downstream = buildDownstreamConfig(config)
                val forwarder = HttpTranscriptionForwarder(downstream)
            }
        """.trimIndent()
    }
}
