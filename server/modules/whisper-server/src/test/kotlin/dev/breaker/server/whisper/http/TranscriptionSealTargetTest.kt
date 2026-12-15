package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.SealTargetKey
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class TranscriptionSealTargetTest {

    private val opened = ArrayList<TempDatabase>()

    private fun openStore(): JobStore {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    @After
    fun closeDatabases() {
        for (temp in opened) {
            temp.close()
        }
    }

    // A canonical 44-char base64 key (32 zero bytes encoded)
    private val CANONICAL_KEY: String = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    // A 44-char NON-canonical key (decodes to 32 bytes but re-encodes differently)
    private val NON_CANONICAL_KEY: String = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="

    // 43-char key (too short)
    private val SHORT_KEY: String = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    // 45-char key (too long)
    private val LONG_KEY: String = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    private suspend fun HttpClient.postAudio(
        body: MultiPartFormDataContent,
        tokenCheck: TokenCheck = FakeTokenCheck()
    ): HttpResponse = post("/v1/audio/transcriptions") {
        header("Authorization", "Bearer test-token")
        setBody(body)
    }

    private suspend fun HttpClient.poll(jobId: Long): HttpResponse = get("/v1/jobs/$jobId") {
        header("Authorization", "Bearer test-token")
    }

    /** Agent token with canonical key -> stored job's sealTarget equals the key */
    @Test
    fun `agent token with canonical key stores the key as seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "agent", CANONICAL_KEY) }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertEquals(CANONICAL_KEY, store.sealTarget(jobId))
        }
    }

    /** Agent token with no key -> null sealTarget */
    @Test
    fun `agent token with no key stores null seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "agent", null) }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertNull(store.sealTarget(jobId))
        }
    }

    /** Agent token with blank key -> null sealTarget */
    @Test
    fun `agent token with blank key stores null seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "agent", "") }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertNull(store.sealTarget(jobId))
        }
    }

    /** Agent token with 44-char NON-canonical key -> request accepted, sealTarget null */
    @Test
    fun `agent token with 44-char non-canonical key is accepted and stores null seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "agent", NON_CANONICAL_KEY) }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertNull(store.sealTarget(jobId))
        }
    }

    /** Session token with a key -> null sealTarget */
    @Test
    fun `session token with a key stores null seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "session", CANONICAL_KEY) }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertNull(store.sealTarget(jobId))
        }
    }

    /** 43-char key -> accepted, sealTarget null */
    @Test
    fun `agent token with 43-char key is accepted and stores null seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "agent", SHORT_KEY) }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertNull(store.sealTarget(jobId))
        }
    }

    /** 45-char key -> accepted, sealTarget null */
    @Test
    fun `agent token with 45-char key is accepted and stores null seal target`() {
        val store = openStore()
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(OWNER_ACCOUNT_ID, "agent", LONG_KEY) }
        withTranscriptionApi(store, tokenCheck = tokenCheck) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m"))
            assertEquals(202, response.status.value)
            val jobId = response.bodyAsText().let { it.substringAfter("\"job_id\":\"").substringBefore("\"") }.toLong()
            assertNull(store.sealTarget(jobId))
        }
    }
}