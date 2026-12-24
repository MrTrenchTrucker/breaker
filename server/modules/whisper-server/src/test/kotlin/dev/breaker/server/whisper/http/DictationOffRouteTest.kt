package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.MultiPartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** POST /v1/audio/transcriptions while the admin has switched transcription off. */
internal class DictationOffRouteTest : TempDatabaseTest() {

    private var off = true
    private var asked = 0
    private var woken = 0
    private var uploadRead = false
    private var tokenAnswer: TokenAnswer = TokenAnswer.Live(7L, "session")

    private val readMultipart: suspend ApplicationCall.() -> MultiPartData = {
        uploadRead = true
        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
    }

    private fun api(
        store: JobStore,
        agentLimit: AgentRateLimit? = null,
        userLimit: UserRateLimit? = null,
        dictationOff: (suspend () -> Boolean)? = {
            asked += 1
            off
        },
    ): TranscriptionApi = TranscriptionApi(
        store,
        { woken += 1 },
        readMultipart = readMultipart,
        tokenCheck = FakeTokenCheck { tokenAnswer },
        limit = agentLimit,
        userLimit = userLimit,
        dictationOff = dictationOff,
    )

    private fun openStore(): JobStore = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))

    private suspend fun HttpClient.dictate(): HttpResponse = post("/v1/audio/transcriptions") {
        header("Authorization", "Bearer tok")
        setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
    }

    @Test
    fun `switched off is a 503 of its own without Retry-After and nothing is read or queued`() {
        val store = openStore()
        testApplication {
            application { api(store).install(this) }
            val response = client.dictate()

            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertEquals("{\"error\":\"transcription is switched off\"}", response.bodyAsText())
            assertNull("whisper-server: nobody knows when to come back", response.headers["Retry-After"])
            assertFalse("whisper-server: the upload is not read", uploadRead)
            assertEquals("whisper-server: the worker is not woken", 0, woken)
            assertNull("whisper-server: nothing is queued", store.get(1L))
        }
    }

    @Test
    fun `a refused dictation uses no slot of the account and none of the agent token`() {
        for (kind in listOf("session", "agent")) {
            tokenAnswer = TokenAnswer.Live(7L, kind)
            off = true
            val clock = MutableClock(JobFixtures.START)
            val store = openStore()
            testApplication {
                application { api(store, AgentRateLimit(1, clock), UserRateLimit(1, clock)).install(this) }
                repeat(2) { assertEquals(HttpStatusCode.ServiceUnavailable, client.dictate().status) }
                off = false
                assertEquals("whisper-server: the one slot of the $kind token is free", HttpStatusCode.Accepted, client.dictate().status)
                assertEquals("whisper-server: and there is only one", HttpStatusCode.TooManyRequests, client.dictate().status)
            }
        }
    }

    @Test
    fun `a refused token stays a 401 and an unavailable token check stays its own 503`() {
        testApplication {
            application { api(openStore()).install(this) }

            tokenAnswer = TokenAnswer.NotLive
            val refused = client.dictate()
            assertEquals(HttpStatusCode.Unauthorized, refused.status)
            assertEquals("{\"error\":\"unauthorized\"}", refused.bodyAsText())

            tokenAnswer = TokenAnswer.Unavailable
            assertEquals("{\"error\":\"unavailable\"}", client.dictate().bodyAsText())
            assertEquals("whisper-server: the setting is no business of a caller without a live token", 0, asked)
        }
    }

    @Test
    fun `not switched off and no setting at all both queue the dictation`() {
        off = false
        for (built in listOf(api(openStore()), api(openStore(), dictationOff = null))) {
            testApplication {
                application { built.install(this) }
                assertEquals(HttpStatusCode.Accepted, client.dictate().status)
            }
        }
        assertEquals("whisper-server: both dictations wake the worker", 2, woken)
    }

    @Test
    fun `a queued job can be polled while transcription is off`() {
        off = false
        testApplication {
            application { api(openStore()).install(this) }
            assertEquals(HttpStatusCode.Accepted, client.dictate().status)
            off = true
            val poll = client.get("/v1/jobs/1") { header("Authorization", "Bearer tok") }
            assertEquals(HttpStatusCode.OK, poll.status)
        }
    }
}
