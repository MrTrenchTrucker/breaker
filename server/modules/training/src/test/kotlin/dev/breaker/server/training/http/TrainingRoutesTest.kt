package dev.breaker.server.training.http

import dev.breaker.server.training.FakeTokens
import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.store.ClaimedJob
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.worker.sha256Hex
import dev.breaker.shared.api.training.TrainingContract
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingRoutesTest {
    private val pair = Fixtures.store()
    private val store: TrainingStore = pair.first
    private val tokens = FakeTokens.standard()
    private val wakes = AtomicInteger()

    @After
    fun close() = pair.second.close()

    private fun app(limits: RateLimits? = null, s: TrainingStore = store, block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application { TrainingApi(s, tokens, limits) { wakes.incrementAndGet() }.install(this) }
            block()
        }

    private suspend fun ApplicationTestBuilder.upload(
        kind: String = "wake",
        id: String = "sample-1",
        body: ByteArray = Fixtures.wav(),
        token: String? = FakeTokens.ALICE,
    ): HttpResponse = client.put("/v1/training/samples/$kind/$id") {
        token?.let { header("Authorization", "Bearer $it") }
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.call(method: String, path: String, token: String? = FakeTokens.ALICE): HttpResponse {
        val auth: io.ktor.client.request.HttpRequestBuilder.() -> Unit = { token?.let { header("Authorization", "Bearer $it") } }
        return when (method) {
            "GET" -> client.get(path, auth)
            "POST" -> client.post(path, auth)
            "DELETE" -> client.delete(path, auth)
            else -> error(method)
        }
    }

    @Test
    fun every_operation_answers_401_403_and_503_from_the_token_check() = app {
        val ops = listOf("GET" to "/v1/training/jobs/job-1", "GET" to "/v1/training/jobs/job-1/model", "POST" to "/v1/training/jobs",
            "DELETE" to "/v1/training/samples", "DELETE" to "/v1/training/model")
        for ((m, p) in ops) {
            assertEquals("$m $p without a token", HttpStatusCode.Unauthorized, call(m, p, token = null).status)
            assertEquals("$m $p with a dead token", HttpStatusCode.Unauthorized, call(m, p, token = "tok-dead").status)
            val agent = call(m, p, token = FakeTokens.AGENT)
            assertEquals("$m $p with an agent token", HttpStatusCode.Forbidden, agent.status)
            assertEquals(Errors.FORBIDDEN, agent.bodyAsText())
            val down = call(m, p, token = FakeTokens.BROKEN)
            assertEquals("$m $p when the check is down", HttpStatusCode.ServiceUnavailable, down.status)
            assertEquals(Errors.UNAVAILABLE, down.bodyAsText())
        }
        assertEquals(HttpStatusCode.Unauthorized, upload(token = null).status)
        assertEquals(HttpStatusCode.Forbidden, upload(token = FakeTokens.AGENT).status)
        assertEquals(HttpStatusCode.ServiceUnavailable, upload(token = FakeTokens.BROKEN).status)
    }

    @Test
    fun writes_use_the_token_and_reads_only_peek() = app {
        upload()
        call("POST", "/v1/training/jobs")
        call("DELETE", "/v1/training/model")
        assertEquals(3, tokens.uses.get())
        assertEquals(0, tokens.peeks.get())
        call("GET", "/v1/training/jobs/job-1")
        call("GET", "/v1/training/jobs/job-1/model")
        assertEquals("reads must not move the session's expiry", 3, tokens.uses.get())
        assertEquals(2, tokens.peeks.get())
    }

    @Test
    fun an_upload_answers_its_receipt_and_a_repeat_answers_the_same() = app {
        val first = upload(body = Fixtures.wav(100))
        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals("""{"sample_id":"sample-1","kind":"wake","size_bytes":244,"count":1}""", first.bodyAsText())
        val again = upload(body = Fixtures.wav(100))
        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(first.bodyAsText(), again.bodyAsText())
    }

    @Test
    fun upload_input_is_checked_without_echoing_it() = app {
        val badKind = upload(kind = "WAKE")
        assertEquals(HttpStatusCode.BadRequest, badKind.status)
        assertEquals(Errors.BAD_KIND, badKind.bodyAsText())
        val badId = upload(id = "a".repeat(65))
        assertEquals(HttpStatusCode.BadRequest, badId.status)
        assertFalse(badId.bodyAsText().contains("aaaa"))
        assertEquals(Errors.EMPTY_BODY, upload(body = ByteArray(0)).bodyAsText())
    }

    @Test
    fun the_size_cap_takes_exactly_131072_bytes_and_refuses_one_more() = app {
        assertEquals(HttpStatusCode.OK, upload(id = "max", body = ByteArray(TrainingContract.MAX_SAMPLE_BYTES)).status)
        val over = upload(id = "over", body = ByteArray(TrainingContract.MAX_SAMPLE_BYTES + 1))
        assertEquals(HttpStatusCode.PayloadTooLarge, over.status)
        assertEquals(Errors.TOO_LARGE, over.bodyAsText())
    }

    @Test
    fun a_twenty_first_sample_is_a_409() = app {
        for (i in 1..20) assertEquals(HttpStatusCode.OK, upload(id = "s$i").status)
        val full = upload(id = "s21")
        assertEquals(HttpStatusCode.Conflict, full.status)
        assertEquals(Errors.SAMPLES_FULL, full.bodyAsText())
    }

    @Test
    fun a_start_is_202_then_200_with_the_same_job_and_wakes_the_worker_once() = app {
        val first = call("POST", "/v1/training/jobs")
        assertEquals(HttpStatusCode.Accepted, first.status)
        assertEquals("""{"job_id":"job-1","state":"queued"}""", first.bodyAsText())
        val again = call("POST", "/v1/training/jobs")
        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(first.bodyAsText(), again.bodyAsText())
        assertEquals(1, wakes.get())
    }

    @Test
    fun status_carries_failure_only_when_failed_and_another_users_job_is_404() = app {
        call("POST", "/v1/training/jobs")
        assertEquals("""{"job_id":"job-1","state":"queued"}""", call("GET", "/v1/training/jobs/job-1").bodyAsText())
        val claimed = store.claimNext()!!
        store.finishFailed(claimed, dev.breaker.shared.api.TrainingJobFailure.TOO_FEW_SAMPLES)
        assertEquals("""{"job_id":"job-1","state":"failed","failure":"too_few_samples"}""", call("GET", "/v1/training/jobs/job-1").bodyAsText())
        val bob = call("GET", "/v1/training/jobs/job-1", token = FakeTokens.BOB)
        val unknown = call("GET", "/v1/training/jobs/job-404")
        assertEquals(HttpStatusCode.NotFound, bob.status)
        assertEquals("another user's job and an unknown job answer the same", unknown.bodyAsText(), bob.bodyAsText())
        assertEquals(HttpStatusCode.BadRequest, call("GET", "/v1/training/jobs/bad.id").status)
    }

    @Test
    fun the_model_download_carries_the_three_headers_and_both_kinds_get_the_same_bytes() = app {
        call("POST", "/v1/training/jobs")
        assertEquals("not done yet", HttpStatusCode.Conflict, call("GET", "/v1/training/jobs/job-1/model").status)
        val archive = Fixtures.archive()
        val claimed: ClaimedJob = store.claimNext()!!
        assertTrue(store.finishDone(claimed, archive, sha256Hex(archive), 20))
        val wake = call("GET", "/v1/training/jobs/job-1/model")
        assertEquals(HttpStatusCode.OK, wake.status)
        assertArrayEquals(archive, wake.bodyAsBytes())
        assertEquals(sha256Hex(archive), wake.headers[TrainingContract.HEADER_MODEL_SHA256])
        assertEquals(archive.size.toString(), wake.headers[TrainingContract.HEADER_MODEL_SIZE_BYTES])
        assertEquals("20", wake.headers[TrainingContract.HEADER_MODEL_SAMPLES_USED])
        val send = call("GET", "/v1/training/jobs/job-1/model?kind=send")
        assertArrayEquals(archive, send.bodyAsBytes())
        assertEquals(HttpStatusCode.BadRequest, call("GET", "/v1/training/jobs/job-1/model?kind=both").status)
        assertEquals("bob cannot download alice's model", HttpStatusCode.NotFound, call("GET", "/v1/training/jobs/job-1/model", FakeTokens.BOB).status)
        assertEquals(HttpStatusCode.NoContent, call("DELETE", "/v1/training/model").status)
        assertEquals("a deleted model is 404", HttpStatusCode.NotFound, call("GET", "/v1/training/jobs/job-1/model").status)
        assertEquals("the delete is idempotent", HttpStatusCode.NoContent, call("DELETE", "/v1/training/model").status)
    }

    @Test
    fun deleting_samples_is_idempotent_and_leaves_none() = app {
        assertEquals(HttpStatusCode.NoContent, call("DELETE", "/v1/training/samples").status)
        upload(id = "a")
        assertEquals(HttpStatusCode.NoContent, call("DELETE", "/v1/training/samples").status)
        val after = upload(id = "b")
        assertTrue("the count restarts at one", after.bodyAsText().endsWith("\"count\":1}"))
    }

    @Test
    fun a_store_failure_is_a_fixed_503() {
        val (broken, db) = Fixtures.store()
        db.close()
        app(s = broken) {
            val r = upload()
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Errors.UNAVAILABLE, r.bodyAsText())
        }
    }

    @Test
    fun health_needs_no_token() = app {
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
    }

    @Test
    fun a_spent_bucket_answers_429_with_retry_after_and_a_fixed_body_per_account() {
        val clock = Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC)
        app(limits = RateLimits(clock)) {
            repeat(Bucket.START.perMinute) { call("POST", "/v1/training/jobs") }
            val limited = call("POST", "/v1/training/jobs")
            assertEquals(HttpStatusCode.TooManyRequests, limited.status)
            assertEquals("60", limited.headers["Retry-After"])
            assertEquals(Errors.RATE_LIMITED, limited.bodyAsText())
            assertEquals("another account keeps its own budget", HttpStatusCode.Accepted, call("POST", "/v1/training/jobs", FakeTokens.BOB).status)
            assertEquals("another bucket keeps its own budget", HttpStatusCode.OK, upload().status)
        }
    }

    @Test
    fun the_routes_never_send_a_job_of_one_user_to_another_through_the_store() = runBlocking {
        // The store's account filter is what the routes rely on: a job id alone reaches nothing.
        store.startJob(FakeTokens.ALICE_ID)
        assertEquals(null, store.jobStatus(FakeTokens.BOB_ID, "job-1"))
    }
}
