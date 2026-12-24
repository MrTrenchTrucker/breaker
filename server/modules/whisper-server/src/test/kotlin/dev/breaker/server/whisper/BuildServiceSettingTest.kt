package dev.breaker.server.whisper

import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.worker.DownstreamConfig
import dev.breaker.server.whisper.worker.LoopbackAnswer
import dev.breaker.server.whisper.worker.LoopbackService
import dev.breaker.server.whisper.worker.ServiceAnswer
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The saved setting on its way from the configuration to the worker, the check and the api. The builders are
 * checked on what they return. main() is not reachable from a behaviour test, so its half is read from the source
 * without its comments, and a control runs the same rule on samples that break it.
 */
internal class BuildServiceSettingTest {

    private val syncApi = LoopbackService { LoopbackAnswer(200, "{\"saved\":false}") }

    @After
    fun close() {
        syncApi.close()
    }

    private fun config(): WhisperConfig = WhisperConfig(
        bindAddress = "bind.example",
        port = 8080,
        databasePath = "unused.db",
        forwarderBaseUrl = "http://Speech.Example:9000/base",
        syncApiBaseUrl = syncApi.baseUrl,
        syncApiServiceKey = "svc-key",
        forwarderModel = "large-v3",
    )

    @Test
    fun `the built setting asks the configured sync-api with the configured key and keeps the answer ten seconds`() {
        var nowNanos = 0L
        val environment = DownstreamConfig(baseUrl = "http://environment.example")
        val setting = buildServiceSetting(config(), environment) { nowNanos }

        val first = runBlocking { setting.current() }
        nowNanos = Duration.ofSeconds(10).toNanos() - 1
        runBlocking { setting.current() }

        assertTrue("whisper-server: nothing is saved, so the environment's service is used", first is ServiceAnswer.Use)
        assertSame(environment, (first as ServiceAnswer.Use).target)
        assertEquals("svc-key", syncApi.requests.single().header("X-service-key"))

        nowNanos += 1
        runBlocking { setting.current() }
        assertEquals("whisper-server: the given source times the answer", 2, syncApi.requests.size)
    }

    @Test
    fun `the configured model reaches the downstream config`() {
        assertEquals("large-v3", buildDownstreamConfig(config()).model)
    }

    @Test
    fun `the environment hosts are the two configured ones as written`() {
        assertEquals(setOf("Speech.Example", "127.0.0.1"), environmentHosts(config()))
    }

    /** The parts of the wiring that are missing from the main() in [source]. */
    private fun missingIn(source: String): List<String> {
        val code = source.replace(Regex("""/\*[\s\S]*?\*/"""), " ").replace(Regex("//[^\n]*"), " ")
        val start = code.indexOf("fun main()")
        if (start < 0) return listOf("fun main()")
        val main = code.substring(start).substringBefore("\n}").split(Regex("\\s+")).joinToString(" ")
        return WIRING.filter { !main.contains(it) }
    }

    @Test
    fun `main gives the one setting to the worker, the check and the api and checks the resolver first`() {
        val source = File("src/main/kotlin/dev/breaker/server/whisper/WhisperServer.kt")
        assertTrue("whisper-server: WhisperServer.kt must exist: ${source.absolutePath}", source.isFile)
        assertEquals("whisper-server: missing in main()", emptyList<String>(), missingIn(source.readText()))
    }

    @Test
    fun `the main rule reports each missing part and a comment does not satisfy it`() {
        val sample = WIRING.joinToString("\n    ", prefix = "fun main() {\n    ", postfix = "\n}")
        assertEquals("whisper-server: the sample must pass", emptyList<String>(), missingIn(sample))
        for (part in WIRING) {
            for (broken in listOf("", "// $part", "/* $part */")) {
                assertEquals("whisper-server: '$broken' in place of '$part'", listOf(part), missingIn(sample.replace(part, broken)))
            }
        }
    }

    private companion object {
        val WIRING = listOf(
            "val config = WhisperConfig.fromEnv() requireCheckedResolver(environmentHosts(config))",
            "val setting = buildServiceSetting(config, downstream)",
            "ForwarderHealthCheck(downstream).following(setting)",
            ", setting = setting::current,",
            "dictationOff = setting::isSwitchedOff,",
        )
    }
}
