package dev.breaker.server.whisper.worker

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The check of the service in use: always read fresh, and /v1/models asked after a 404 and after nothing else. */
internal class ForwarderHealthModelsStepTest {

    private var health = 200
    private var models = 200
    private val service = LoopbackService { request -> LoopbackAnswer(if (request.path == "/health") health else models) }
    private var stored: StoredSetting = StoredSetting.Saved(service.baseUrl, true, "key-of-a")
    private var reads = 0
    private val environment = LoopbackService { LoopbackAnswer(200) }
    private val environmentConfig = DownstreamConfig(baseUrl = environment.baseUrl)
    private val setting = ServiceSetting(
        SettingReader {
            reads += 1
            stored
        },
        environmentConfig,
    ) { 0L }
    private val check = ForwarderHealthCheck(environmentConfig).following(setting)

    @After
    fun close() {
        service.close()
        environment.close()
    }

    private fun askOnce(): ForwarderHealthState = runBlocking { withTimeout(30_000L) { check.check() } }

    @Test
    fun `after a 404 the models path decides`() {
        health = 404
        val expected = mapOf(
            200 to ForwarderHealthState.REACHABLE,
            401 to ForwarderHealthState.KEY_REFUSED,
            403 to ForwarderHealthState.KEY_REFUSED,
            404 to ForwarderHealthState.NOT_REACHABLE,
            500 to ForwarderHealthState.NOT_REACHABLE,
        )
        for ((status, wanted) in expected) {
            models = status
            service.requests.clear()
            assertEquals("whisper-server: /v1/models answers $status", wanted, askOnce())
            assertEquals("whisper-server: one more question, no third", listOf("/health", "/v1/models"), service.paths())
            assertEquals(
                "whisper-server: both questions carry the key",
                listOf<String?>("Bearer key-of-a", "Bearer key-of-a"),
                service.requests.map { it.header("Authorization") },
            )
        }
        assertEquals("whisper-server: only the saved address is asked", 0, environment.requests.size)
    }

    @Test
    fun `after any other status the models path is not asked`() {
        val expected = mapOf(
            200 to ForwarderHealthState.REACHABLE,
            302 to ForwarderHealthState.NOT_REACHABLE,
            401 to ForwarderHealthState.KEY_REFUSED,
            403 to ForwarderHealthState.KEY_REFUSED,
            405 to ForwarderHealthState.NOT_REACHABLE,
            500 to ForwarderHealthState.NOT_REACHABLE,
            503 to ForwarderHealthState.NOT_REACHABLE,
        )
        for ((status, wanted) in expected) {
            health = status
            service.requests.clear()
            assertEquals("whisper-server: /health answers $status", wanted, askOnce())
            assertEquals("whisper-server: no second question after $status", listOf("/health"), service.paths())
        }
    }

    @Test
    fun `a redirect is not followed by either question and its target is never asked`() {
        // The environment's service stands in for any other address; it would answer 200.
        val redirect = LoopbackAnswer(302, headers = mapOf("Location" to environment.baseUrl + "/health"))
        service.answer = { redirect }
        assertEquals(ForwarderHealthState.NOT_REACHABLE, askOnce())
        assertEquals("whisper-server: the first question ends the check", listOf("/health"), service.paths())

        service.answer = { request -> if (request.path == "/health") LoopbackAnswer(404) else redirect }
        assertEquals(ForwarderHealthState.NOT_REACHABLE, askOnce())
        assertEquals(listOf("/health", "/health", "/v1/models"), service.paths())

        assertEquals("whisper-server: the target of the redirect must get no request", 0, environment.requests.size)
    }

    @Test
    fun `switched off and unknown are answers of their own and send nothing`() {
        stored = StoredSetting.NoAnswer
        assertEquals(ForwarderHealthState.SETTING_UNKNOWN, askOnce())
        assertEquals("setting_unknown", ForwarderHealthState.SETTING_UNKNOWN.wire)

        stored = StoredSetting.Saved(service.baseUrl, false, "key-of-a")
        assertEquals(ForwarderHealthState.SWITCHED_OFF, askOnce())
        assertEquals("switched_off", ForwarderHealthState.SWITCHED_OFF.wire)

        assertEquals("whisper-server: nobody is asked", 0, service.requests.size + environment.requests.size)
    }

    @Test
    fun `each check reads the setting again although no time has passed`() {
        assertEquals(ForwarderHealthState.REACHABLE, askOnce())
        assertEquals(listOf("/health"), service.paths())

        stored = StoredSetting.NothingSaved
        assertEquals(ForwarderHealthState.REACHABLE, askOnce())

        assertEquals("whisper-server: the second check asks the service that is in use then", listOf("/health"), environment.paths())
        assertNull("whisper-server: the key stays with its address", environment.requests.single().header("Authorization"))
        assertEquals("whisper-server: the replaced service is asked no more", 1, service.requests.size)
        assertEquals(2, reads)
    }

    @Test
    fun `an answer whose body does not end is not reachable within the time limit`() {
        val held = CountDownLatch(1)
        service.answer = { LoopbackAnswer(200, "late", holdBody = held) }
        val startNanos = System.nanoTime()
        val answered = try {
            askOnce()
        } finally {
            held.countDown()
        }
        val seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0
        assertEquals(ForwarderHealthState.NOT_REACHABLE, answered)
        // The limit is two seconds for a question; the fake holds for twenty.
        assertTrue("whisper-server: the wait must be bounded, was $seconds s", seconds < 8.0)
    }

    @Test
    fun `a saved address or key that cannot be sent is not reachable`() {
        stored = StoredSetting.Saved("http://whisper_server:8080", true, null)
        assertEquals(ForwarderHealthState.NOT_REACHABLE, askOnce())
        stored = StoredSetting.Saved(service.baseUrl, true, "key\nX-More: 1")
        assertEquals(ForwarderHealthState.NOT_REACHABLE, askOnce())
        assertEquals(0, service.requests.size)
    }
}
