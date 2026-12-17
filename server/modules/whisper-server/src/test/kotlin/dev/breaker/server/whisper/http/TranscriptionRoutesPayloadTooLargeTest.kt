package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class TranscriptionRoutesPayloadTooLargeTest {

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

    /** One byte over the upload cap, as a file part under the usual field name. */
    private suspend fun HttpClient.postOverCap(): HttpResponse =
        post("/v1/audio/transcriptions") {
            header("Authorization", "Bearer test-token")
            setBody(multipartBody(file = ByteArray((MAX_AUDIO_BYTES + 1).toInt()), model = "m"))
        }

    @Test
    fun `an upload one byte over the cap is answered 413 with the contract code payload_too_large`() {
        val store = openStore()
        withTranscriptionApi(store) { client ->
            val response = client.postOverCap()
            assertEquals(413, response.status.value)
            assertEquals("{\"error\":\"payload_too_large\"}", response.bodyAsText())
            assertTrue(
                "the 413 answer must stay application/json, got: ${response.headers["Content-Type"]}",
                response.headers["Content-Type"]?.startsWith("application/json") == true,
            )
        }
    }

    @Test
    fun `the 413 answer body is a bare error code and not a sentence`() {
        val store = openStore()
        withTranscriptionApi(store) { client ->
            val body = client.postOverCap().bodyAsText()
            assertTrue(
                "the 413 body must be a bare error code with no space in it, got: $body",
                !body.contains(" "),
            )
            assertEquals("{\"error\":\"payload_too_large\"}", body)
        }
    }
}
