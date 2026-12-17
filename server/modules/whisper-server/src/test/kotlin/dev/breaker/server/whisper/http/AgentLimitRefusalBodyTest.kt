package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The agent limiter's refusal, on both routes: the body is the exact text of the limit and Retry-After is
 *  present. The clock does not move, so the Retry-After of a first refusal is the whole minute. */
internal class AgentLimitRefusalBodyTest {

    private val opened = ArrayList<AutoCloseable>()

    private fun openStore(): JobStore {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    @After
    fun closeDatabases() {
        for (temp in opened) temp.close()
    }

    private fun agentApi(store: JobStore): TranscriptionApi = TranscriptionApi(
        store,
        {},
        tokenCheck = FakeTokenCheck { TokenAnswer.Live(1L, "agent") },
        limit = AgentRateLimit(1, MutableClock(JobFixtures.START)),
    )

    @Test
    fun `an agent refused enqueue answers the exact limit body and the whole minute as Retry-After`() {
        val api = agentApi(openStore())
        testApplication {
            application { api.install(this) }
            val first = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok-a")
                setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
            }
            assertEquals("the first enqueue is under the cap", 202, first.status.value)
            val refused = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok-a")
                setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
            }
            assertEquals("the second enqueue is over the cap", 429, refused.status.value)
            assertEquals("the enqueue refusal body is the exact text of the limit", "{\"error\":\"rate limit exceeded\"}", refused.bodyAsText())
            assertEquals("the enqueue refusal carries the whole minute as Retry-After", "60", refused.headers["Retry-After"])
        }
    }

    @Test
    fun `an agent refused poll answers the exact limit body and the whole minute as Retry-After`() {
        val api = agentApi(openStore())
        testApplication {
            application { api.install(this) }
            val first = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-a") }
            assertEquals("the first poll is under the cap, so the unknown job is 404", 404, first.status.value)
            val refused = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-a") }
            assertEquals("the second poll is over the cap", 429, refused.status.value)
            assertEquals("the poll refusal body is the exact text of the limit", "{\"error\":\"rate limit exceeded\"}", refused.bodyAsText())
            assertEquals("the poll refusal carries the whole minute as Retry-After", "60", refused.headers["Retry-After"])
        }
    }
}
