package dev.breaker.server.whisper

import dev.breaker.server.whisper.http.FakeTokenCheck
import dev.breaker.server.whisper.http.TokenAnswer
import dev.breaker.server.whisper.http.TranscriptionApi
import dev.breaker.server.whisper.http.UserRateLimit
import dev.breaker.server.whisper.http.UserLimitResult
import dev.breaker.server.whisper.http.multipartBody
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.config.WhisperConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.ktor.http.content.MultiPartData
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route-level tests for the per-account poll rate limit (E6c). Applies ONLY to session
 *  tokens on GET /v1/jobs/{job_id}: key is accountId, in-memory fixed window, always on
 *  (default 120), 429 with Retry-After. Agent tokens are NOT counted by this limiter (they
 *  have their own per-agent-token limit). Uses the real TranscriptionApi with a real
 *  UserRateLimit wired as pollLimit. */
internal class PollRateLimitRouteTest {

    private val start = Instant.ofEpochSecond(1_700_000_000)
    private val opened = java.util.ArrayList<AutoCloseable>()

    private fun openStore(): JobStore {
        val temp = dev.breaker.server.whisper.db.TestDatabases.openTemp()
        opened.add(temp)
        return dev.breaker.server.whisper.jobs.JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    private fun closeAll() {
        for (c in opened) c.close()
    }

    private suspend fun HttpClient.postBearer(
        path: String,
        body: MultiPartFormDataContent,
        token: String,
    ): HttpResponse =
        post(path) {
            header("Authorization", "Bearer $token")
            setBody(body)
        }

    private suspend fun HttpClient.getBearer(
        path: String,
        token: String,
    ): HttpResponse =
        get(path) {
            header("Authorization", "Bearer $token")
        }

    private fun newBody(): MultiPartFormDataContent = multipartBody(file = JobFixtures.audio(1), model = "m")

    private fun apiWithPollLimit(store: JobStore, pollCap: Int): TranscriptionApi {
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(7L, "session") }
        val pollLimit = UserRateLimit(pollCap, MutableClock(start))
        return TranscriptionApi(store, {}, tokenCheck = tokenCheck, pollLimit = pollLimit)
    }

    /** Enqueues a job and returns its id. */
    private suspend fun HttpClient.enqueueJob(token: String): Long {
        val response = postBearer("/v1/audio/transcriptions", newBody(), token)
        assertEquals(202, response.status.value)
        val body = response.bodyAsText()
        val jobId = body.substringAfter("\"job_id\":\"").substringBefore("\"").toLong()
        return jobId
    }

    @Test
    fun `poll rate limit default 120 session token up to cap polls allowed then next is 429`() {
        val store = openStore()
        val limit = UserRateLimit(2, MutableClock(start)) // use 2 for test speed
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(7L, "session") }
        testApplication {
            application {
                TranscriptionApi(store, {}, tokenCheck = tokenCheck, pollLimit = limit).install(this)
            }
            val jobId = client.enqueueJob("tok-s")
            repeat(2) {
                val poll = client.getBearer("/v1/jobs/$jobId", "tok-s")
                assertEquals("poll $it under cap is allowed", 200, poll.status.value)
            }
            val over = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals("poll over cap is 429", 429, over.status.value)
            assertEquals("Retry-After present", "60", over.headers["Retry-After"])
        }
        closeAll()
    }

    @Test
    fun `poll rate limit agent token on poll is NOT limited by poll limit`() {
        val store = openStore()
        val pollLimit = UserRateLimit(1, MutableClock(start)) // cap 1
        val agentLimit = dev.breaker.server.whisper.http.AgentRateLimit(100, MutableClock(start)) // generous: > 21
        var kind = "agent"
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(7L, kind) }
        testApplication {
            application {
                TranscriptionApi(store, {}, tokenCheck = tokenCheck, limit = agentLimit, pollLimit = pollLimit).install(this)
            }
            val jobId = client.enqueueJob("tok-a")
            // Poll many times as agent: pollLimit should NOT count agent tokens
            repeat(20) {
                val poll = client.getBearer("/v1/jobs/$jobId", "tok-a")
                assertEquals("agent poll $it is not limited by poll limit", 200, poll.status.value)
            }
        }
        closeAll()
    }

    @Test
    fun `poll rate limit another account is not affected by this account hitting the cap`() {
        val store = openStore()
        val pollLimit = UserRateLimit(1, MutableClock(start))
        var account = 7L
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(account, "session") }
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = tokenCheck, pollLimit = pollLimit).install(this) }
            val jobId = client.enqueueJob("tok-s")
            val first7 = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals(200, first7.status.value)
            val second7 = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals(429, second7.status.value)
            // Account 8 creates its own job and polls it - should not be limited by account 7's cap
            account = 8L
            val jobId8 = client.enqueueJob("tok-s")
            val first8 = client.getBearer("/v1/jobs/$jobId8", "tok-s")
            assertEquals("another account under its own cap is allowed", 200, first8.status.value)
        }
        closeAll()
    }

    @Test
    fun `poll rate limit the window reopens after 60 s and Retry-After counts down`() {
        val store = openStore()
        val clock = MutableClock(start)
        val pollLimit = UserRateLimit(1, clock)
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(7L, "session") }
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = tokenCheck, pollLimit = pollLimit).install(this) }
            val jobId = client.enqueueJob("tok-s")
            val first = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals(200, first.status.value)
            val second = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals(429, second.status.value)
            assertEquals("the whole minute is left", "60", second.headers["Retry-After"])
            clock.advance(Duration.ofSeconds(30))
            val half = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals("30 s later retry after is 30", 429, half.status.value)
            assertEquals("retry after is 30 after 30 s", "30", half.headers["Retry-After"])
            clock.advance(Duration.ofSeconds(31))
            val reopened = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals("after 60 s a new window opens", 200, reopened.status.value)
        }
        closeAll()
    }

    @Test
    fun `poll rate limit the map stays bounded after the window passes`() {
        val store = openStore()
        val clock = MutableClock(start)
        val pollLimit = UserRateLimit(1, clock)
        var account = 0L
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(account, "session") }
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = tokenCheck, pollLimit = pollLimit).install(this) }
            repeat(100) { index ->
                account = index.toLong()
                val jobId = client.enqueueJob("tok-$index")
                client.getBearer("/v1/jobs/$jobId", "tok-$index")
            }
            assertEquals("100 live windows tracked", 100, pollLimit.size())
            clock.advance(Duration.ofMinutes(1).plus(Duration.ofSeconds(1)))
            account = 999L
            val freshJobId = client.enqueueJob("tok-new")
            val fresh = client.getBearer("/v1/jobs/$freshJobId", "tok-new")
            assertEquals(200, fresh.status.value)
            assertEquals("one live window after a fresh request", 1, pollLimit.size())
        }
        closeAll()
    }

    @Test
    fun `poll rate limit a not live token is 401 and never counted`() {
        val store = openStore()
        val pollLimit = UserRateLimit(1, MutableClock(start))
        // Enqueue with a live token first
        val liveCheck = FakeTokenCheck { TokenAnswer.Live(7L, "session") }
        val jobId = testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = liveCheck, pollLimit = pollLimit).install(this) }
            client.enqueueJob("tok-live")
        }
        // Now poll with NotLive token
        val deadCheck = FakeTokenCheck { TokenAnswer.NotLive }
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = deadCheck, pollLimit = pollLimit).install(this) }
            val first = client.getBearer("/v1/jobs/$jobId", "dead-token")
            assertEquals(401, first.status.value)
            val second = client.getBearer("/v1/jobs/$jobId", "dead-token")
            assertEquals(401, second.status.value)
        }
        closeAll()
    }

    @Test
    fun `poll rate limit the refusal body is the fixed text of the limit`() {
        val store = openStore()
        val pollLimit = UserRateLimit(1, MutableClock(start))
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(7L, "session") }
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = tokenCheck, pollLimit = pollLimit).install(this) }
            val jobId = client.enqueueJob("tok-s")
            client.getBearer("/v1/jobs/$jobId", "tok-s")
            val refused = client.getBearer("/v1/jobs/$jobId", "tok-s")
            assertEquals(429, refused.status.value)
            assertEquals("the body names the limit and nothing else", "{\"error\":\"rate limit exceeded\"}", refused.bodyAsText())
        }
        closeAll()
    }
}

/** Config parse tests for BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN, mirroring UserRateLimitConfigParseTest. */
internal class PollRateLimitConfigParseTest {

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    private fun expectFailure(block: () -> Unit): IllegalStateException {
        return try {
            block()
            throw AssertionError("expected IllegalStateException but nothing was thrown")
        } catch (thrown: Throwable) {
            if (thrown is IllegalStateException) thrown
            else throw AssertionError(
                "expected IllegalStateException but got ${thrown::class.java.name}",
                thrown,
            )
        }
    }

    @Test
    fun `poll rate limit absent means the default 120`() {
        val config = WhisperConfig.fromEnv(baseEnv)
        assertEquals("default poll rate limit when the variable is absent", 120, config.pollRateLimitPerMin)
    }

    @Test
    fun `poll rate limit one parses`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "1")
        val config = WhisperConfig.fromEnv(env)
        assertEquals("cap 1 parses", 1, config.pollRateLimitPerMin)
    }

    @Test
    fun `poll rate limit ten thousand parses at the upper bound`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "10000")
        val config = WhisperConfig.fromEnv(env)
        assertEquals("cap 10000 parses", 10000, config.pollRateLimitPerMin)
    }

    @Test
    fun `poll rate limit blank refuses naming the variable`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "   ")
        val error = expectFailure { WhisperConfig.fromEnv(env) }
        assertTrue(
            "message names BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN: ${error.message}",
            error.message!!.contains("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN"),
        )
    }

    @Test
    fun `poll rate limit zero refuses naming the variable`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "0")
        val error = expectFailure { WhisperConfig.fromEnv(env) }
        assertTrue(
            "message names BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN: ${error.message}",
            error.message!!.contains("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN"),
        )
    }

    @Test
    fun `poll rate limit negative refuses naming the variable`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "-5")
        val error = expectFailure { WhisperConfig.fromEnv(env) }
        assertTrue(
            "message names BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN: ${error.message}",
            error.message!!.contains("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN"),
        )
    }

    @Test
    fun `poll rate limit not a number refuses naming the variable`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "abc")
        val error = expectFailure { WhisperConfig.fromEnv(env) }
        assertTrue(
            "message names BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN: ${error.message}",
            error.message!!.contains("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN"),
        )
    }

    @Test
    fun `poll rate limit above ten thousand refuses naming the variable`() {
        val env = baseEnv + ("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN" to "10001")
        val error = expectFailure { WhisperConfig.fromEnv(env) }
        assertTrue(
            "message names BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN: ${error.message}",
            error.message!!.contains("BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN"),
        )
    }
}