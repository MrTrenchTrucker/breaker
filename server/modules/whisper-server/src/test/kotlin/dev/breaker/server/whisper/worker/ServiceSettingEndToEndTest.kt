package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.buildDownstreamConfig
import dev.breaker.server.whisper.buildServiceSetting
import dev.breaker.server.whisper.buildTranscriptionApi
import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.http.multipartBody
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The parts main() wires, on real connections: sync-api, the environment's speech service and two saved ones are
 * fakes on loopback. Only the time that keeps a setting is moved by hand.
 */
internal class ServiceSettingEndToEndTest : TempDatabaseTest() {

    private val serviceA = LoopbackService.speech("from a")
    private val serviceB = LoopbackService.speech("from b")
    private val environment = LoopbackService.speech("from the environment")

    @Volatile
    private var settingAnswer = LoopbackAnswer(200, NOTHING_SAVED)
    private val syncApi = LoopbackService { request ->
        if (request.path == "/internal/v1/transcription-service") settingAnswer else LoopbackAnswer(200, LIVE_TOKEN)
    }
    private var syncApiRuns = true

    private val config = WhisperConfig(
        bindAddress = "bind.example",
        port = 8080,
        databasePath = "unused.db",
        forwarderBaseUrl = environment.baseUrl,
        syncApiBaseUrl = syncApi.baseUrl,
        syncApiServiceKey = "service-key",
        forwarderModel = "model-x",
    )
    private var nowNanos = 0L
    private val downstream = buildDownstreamConfig(config)
    private val setting = buildServiceSetting(config, downstream) { nowNanos }
    private val check = ForwarderHealthCheck(downstream).following(setting)
    private lateinit var temp: TempDatabase
    private lateinit var store: JobStore
    private lateinit var worker: QueueWorker

    @Before
    fun startTheWorker() {
        temp = openTemp()
        store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        worker = QueueWorker(store, HttpTranscriptionForwarder(downstream), RecordingPause(), setting = setting::current)
    }

    @After
    fun closeTheFakes() {
        serviceA.close()
        serviceB.close()
        environment.close()
        stopSyncApi()
    }

    private fun stopSyncApi() {
        if (syncApiRuns) syncApi.close()
        syncApiRuns = false
    }

    private fun save(service: LoopbackService, key: String?, enabled: Boolean = true) {
        val keyText = if (key == null) "null" else "\"$key\""
        settingAnswer = LoopbackAnswer(
            200, "{\"saved\":true,\"base_url\":\"${service.baseUrl}\",\"enabled\":$enabled,\"api_key\":$keyText}",
        )
    }

    /** Lets the kept setting run out, so the next job looks at sync-api again. */
    private fun passTenSeconds() {
        nowNanos += Duration.ofSeconds(10).toNanos()
    }

    /** Enqueues one job, gives the worker one turn and returns the row of the job. */
    private fun dictateOnce(): RawJob = runBlocking {
        withTimeout(30_000L) {
            val id = store.enqueue(1L, JobFixtures.audio(1))
            assertTrue("whisper-server: the worker must have had something to do", worker.runOnce())
            WorkerFixtures.rawJob(temp.db, id)
        }
    }

    private fun row(id: Long): RawJob = runBlocking { WorkerFixtures.rawJob(temp.db, id) }

    private fun checkOnce(): ForwarderHealthState = runBlocking { withTimeout(30_000L) { check.check() } }

    /** The status, the body and the Retry-After of one dictation sent to the api with the setting wired in. */
    private fun postOnce(): Triple<Int, String, String?> {
        var seen: Triple<Int, String, String?>? = null
        testApplication {
            application {
                buildTranscriptionApi(store, {}, config, { 0L }, dictationOff = setting::isSwitchedOff).install(this)
            }
            val response = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok")
                setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
            }
            seen = Triple(response.status.value, response.bodyAsText(), response.headers["Retry-After"])
        }
        return seen!!
    }

    private fun assertDone(text: String, row: RawJob) {
        assertEquals("whisper-server: the job must be done, error ${row.error}", "done", row.status)
        assertTrue("whisper-server: the text must be '$text': ${row.result}", row.result.orEmpty().contains(text))
    }

    private fun assertNothingSent(name: String, service: LoopbackService) =
        assertEquals("whisper-server: $name must get no request", emptyList<String>(), service.paths())

    private fun assertNeverSaw(secret: String, service: LoopbackService) {
        for (request in service.requests) {
            assertFalse("whisper-server: '$secret' in ${request.path}", request.everything().contains(secret))
        }
    }

    @Test
    fun `a changed setting moves the next job without a restart and the key of a never reaches b`() {
        save(serviceA, KEY_OF_A)
        assertDone("from a", dictateOnce())
        assertEquals("Bearer $KEY_OF_A", serviceA.requests.single().header("Authorization"))
        assertTrue("whisper-server: the configured model is sent to a saved service", serviceA.requests.single().body.contains("model-x"))

        save(serviceB, null)
        assertDone("from a", dictateOnce())
        passTenSeconds()
        assertDone("from b", dictateOnce())
        assertEquals(ForwarderHealthState.REACHABLE, checkOnce())

        assertEquals(listOf("/v1/audio/transcriptions", "/health"), serviceB.paths())
        assertNeverSaw(KEY_OF_A, serviceB)
        assertEquals("whisper-server: a gets the two jobs of its ten seconds", 2, serviceA.requests.size)
        assertNothingSent("the environment's service", environment)
        for (service in listOf(serviceA, serviceB)) assertNeverSaw("service-key", service)
    }

    @Test
    fun `the check is fresh and the next job follows it at once`() {
        save(serviceA, KEY_OF_A)
        assertDone("from a", dictateOnce())
        save(serviceB, null)
        assertEquals(ForwarderHealthState.REACHABLE, checkOnce())
        assertDone("from b", dictateOnce())
        assertNeverSaw(KEY_OF_A, serviceB)
    }

    @Test
    fun `when sync-api dies the last known service goes on`() {
        save(serviceB, null)
        assertDone("from b", dictateOnce())
        stopSyncApi()
        repeat(2) {
            passTenSeconds()
            assertDone("from b", dictateOnce())
        }
        assertNothingSent("the environment's service", environment)
    }

    @Test
    fun `any answer but nothing saved leaves the environment alone and the job waits untouched`() {
        for (answer in listOf(LoopbackAnswer(404), LoopbackAnswer(403), LoopbackAnswer(503), LoopbackAnswer(200, "rubbish"), LoopbackAnswer(200, "{}"))) {
            settingAnswer = answer
            val waiting = dictateOnce()
            assertEquals("whisper-server: the job waits after ${answer.status} '${answer.body}'", "queued", waiting.status)
            assertEquals(0L, waiting.attempts)
            assertTrue("whisper-server: the audio is kept", waiting.hasAudio)
            assertEquals(ForwarderHealthState.SETTING_UNKNOWN, checkOnce())
            passTenSeconds()
        }
        assertNothingSent("the environment's service", environment)
        assertEquals("whisper-server: an unknown setting refuses nobody", 202, postOnce().first)
    }

    @Test
    fun `a server whose admin saved nothing uses the environment without a key`() {
        assertDone("from the environment", dictateOnce())
        assertEquals(ForwarderHealthState.REACHABLE, checkOnce())
        assertEquals(listOf("/v1/audio/transcriptions", "/health"), environment.paths())
        assertTrue(environment.requests.all { it.header("Authorization") == null })
        assertEquals("whisper-server: the host as written", "127.0.0.1:${environment.port}", environment.requests[0].header("Host"))
    }

    @Test
    fun `switched off nothing is sent anywhere, a new dictation is refused and the waiting one runs later`() {
        save(serviceA, KEY_OF_A, enabled = false)
        val waiting = dictateOnce()
        assertEquals("queued", waiting.status)
        assertEquals(0L, waiting.attempts)
        assertEquals(ForwarderHealthState.SWITCHED_OFF, checkOnce())
        assertEquals(Triple(503, "{\"error\":\"transcription is switched off\"}", null), postOnce())
        for (service in listOf(serviceA, serviceB, environment)) assertNothingSent("a speech service", service)

        save(serviceA, KEY_OF_A)
        passTenSeconds()
        runBlocking { withTimeout(30_000L) { assertTrue(worker.runOnce()) } }
        assertDone("from a", row(1L))
    }

    @Test
    fun `a row that sync-api does not count sends nothing to its address and its key nowhere`() {
        // sync-api says saved false for a row that holds the key of a and the address of b. The members beside it
        // must not count either.
        val withMembers = "{\"saved\":false,\"base_url\":\"${serviceB.baseUrl}\",\"enabled\":true,\"api_key\":\"$KEY_OF_A\"}"
        for (body in listOf(NOTHING_SAVED, withMembers)) {
            settingAnswer = LoopbackAnswer(200, body)
            assertDone("from the environment", dictateOnce())
            assertEquals(ForwarderHealthState.REACHABLE, checkOnce())
            passTenSeconds()
        }
        assertNothingSent("b", serviceB)
        assertNeverSaw(KEY_OF_A, environment)
    }

    @Test
    fun `the stored error of a failing saved service holds neither its key nor its address`() {
        serviceA.answer = { LoopbackAnswer(500, KEY_OF_A) }
        save(serviceA, KEY_OF_A)

        val failed = dictateOnce()

        assertEquals("failed after 4 attempts: whisper-server: the transcription service returned HTTP 500", failed.error)
        assertEquals("whisper-server: each try carries the key to its own address", 4, serviceA.requests.size)
    }

    private companion object {
        const val KEY_OF_A = "key-of-a"
        const val NOTHING_SAVED = "{\"saved\":false}"
        const val LIVE_TOKEN = "{\"account_id\":7,\"kind\":\"session\"}"
    }
}
