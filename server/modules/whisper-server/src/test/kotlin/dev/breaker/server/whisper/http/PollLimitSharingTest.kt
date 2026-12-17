package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.server.testing.testApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The poll limiter is keyed by account and kept apart from the upload limiter: two tokens of one account
 *  share one poll window, and a refused request on one route uses no slot of the other route's limiter. */
internal class PollLimitSharingTest {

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

    private fun session(account: Long): FakeTokenCheck = FakeTokenCheck { TokenAnswer.Live(account, "session") }

    private fun newBody(): MultiPartFormDataContent = multipartBody(file = JobFixtures.audio(1), model = "m")

    @Test
    fun `two session tokens of one account share one poll window`() {
        val api = TranscriptionApi(
            openStore(),
            {},
            tokenCheck = session(7L),
            pollLimit = UserRateLimit(1, MutableClock(JobFixtures.START)),
        )
        testApplication {
            application { api.install(this) }
            val first = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-a") }
            assertEquals("the first poll of the account is under its cap, so the unknown job is 404", 404, first.status.value)
            val second = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-b") }
            assertEquals("a second token of the same account is over the same poll cap", 429, second.status.value)
        }
    }

    @Test
    fun `a refused poll does not use a slot of the upload cap of the same account`() {
        val api = TranscriptionApi(
            openStore(),
            {},
            tokenCheck = session(7L),
            userLimit = UserRateLimit(2, MutableClock(JobFixtures.START)),
            pollLimit = UserRateLimit(1, MutableClock(JobFixtures.START)),
        )
        testApplication {
            application { api.install(this) }
            val enqueued = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok-s")
                setBody(newBody())
            }
            assertEquals("the first upload is under the upload cap of two", 202, enqueued.status.value)
            val polled = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }
            assertEquals("the first poll is under the poll cap of one", 404, polled.status.value)
            val refusedPoll = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }
            assertEquals("the second poll is over the poll cap of one", 429, refusedPoll.status.value)
            val second = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok-s")
                setBody(newBody())
            }
            assertEquals("the refused poll used no upload slot, so the second upload is still allowed", 202, second.status.value)
        }
    }

    @Test
    fun `a refused upload does not use a slot of the poll cap of the same account`() {
        val api = TranscriptionApi(
            openStore(),
            {},
            tokenCheck = session(7L),
            userLimit = UserRateLimit(1, MutableClock(JobFixtures.START)),
            pollLimit = UserRateLimit(2, MutableClock(JobFixtures.START)),
        )
        testApplication {
            application { api.install(this) }
            val first = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok-s")
                setBody(newBody())
            }
            assertEquals("the first upload is under the upload cap of one", 202, first.status.value)
            val refusedUpload = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer tok-s")
                setBody(newBody())
            }
            assertEquals("the second upload is over the upload cap of one", 429, refusedUpload.status.value)
            val poll1 = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }
            assertEquals("the first poll is under the poll cap of two, which the refused upload did not use", 404, poll1.status.value)
            val poll2 = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }
            assertEquals("the second poll is still under the poll cap of two", 404, poll2.status.value)
            val poll3 = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }
            assertEquals("the third poll is over the poll cap of two", 429, poll3.status.value)
        }
    }
}
