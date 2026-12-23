package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.jobs.QueueCap
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.server.request.receiveMultipart
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteReadChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The framing headers of an upload (Content-Length and Transfer-Encoding, refused before a part is
 * read) and the queue caps (503 for a full server, 429 for a full account, each with Retry-After).
 * Bodies are built by hand so their length is known and sent as Content-Length.
 */
internal class TranscriptionRequestCapTest {

    private val opened = ArrayList<TempDatabase>()

    @After
    fun closeDatabases() {
        for (temp in opened) {
            temp.close()
        }
    }

    private fun openStore(
        maxQueuedJobs: Int = Int.MAX_VALUE,
        maxQueuedJobsPerAccount: Int = Int.MAX_VALUE,
    ): Pair<JobStore, TempDatabase> {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        val store = JobStore(
            temp.db,
            MutableClock(JobFixtures.START),
            maxQueuedJobs = maxQueuedJobs,
            maxQueuedJobsPerAccount = maxQueuedJobsPerAccount,
        )
        return store to temp
    }

    /** A multipart body with one file part of [size] bytes. */
    private fun rawUpload(size: Int): ByteArray {
        val head = "--xBOUNDARYx\r\n" +
            "Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n"
        val tail = "\r\n--xBOUNDARYx--\r\n"
        return head.toByteArray(Charsets.US_ASCII) +
            ByteArray(size) { 0x41.toByte() } +
            tail.toByteArray(Charsets.US_ASCII)
    }

    private suspend fun HttpClient.postUpload(body: ByteArray): HttpResponse =
        post("/v1/audio/transcriptions") {
            header("Authorization", "Bearer test-token")
            header(HttpHeaders.ContentType, "multipart/form-data; boundary=xBOUNDARYx")
            header(HttpHeaders.ContentLength, body.size.toString())
            setBody(body)
        }

    private fun countJobs(temp: TempDatabase): Long = runBlocking {
        temp.db.transaction { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM jobs").single() }
    }

    @Test
    fun `a request that declares more than the total body cap is answered 413 before any part is read`() {
        val (store, temp) = openStore()
        val partReads = AtomicInteger(0)
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        partReads.incrementAndGet()
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck(),
                    maxRequestBodyBytes = 1024L,
                ).install(this)
            }
            val response = client.postUpload(rawUpload(2000))
            assertEquals("whisper-server: the status of a body over the total cap", 413, response.status.value)
            assertEquals("{\"error\":\"payload_too_large\"}", response.bodyAsText())
        }
        assertEquals("whisper-server: no part may be read when the declared length is over the cap", 0, partReads.get())
        assertEquals("whisper-server: a refused body enqueues nothing", 0L, countJobs(temp))
    }

    @Test
    fun `a request that declares a length under the total body cap is accepted`() {
        val (store, temp) = openStore()
        testApplication {
            application {
                TranscriptionApi(store, {}, tokenCheck = FakeTokenCheck(), maxRequestBodyBytes = 4096L).install(this)
            }
            val response = client.postUpload(rawUpload(100))
            assertEquals("whisper-server: the status of a body under the total cap", 202, response.status.value)
        }
        assertEquals("whisper-server: the accepted body is enqueued once", 1L, countJobs(temp))
    }

    @Test
    fun `a full server queue answers 503 with Retry-After and the store words and writes nothing`() {
        val (store, temp) = openStore(maxQueuedJobs = 1)
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = FakeTokenCheck()).install(this) }
            val first = client.postUpload(rawUpload(100))
            assertEquals("whisper-server: the first job fits the cap", 202, first.status.value)
            val refused = client.postUpload(rawUpload(100))
            assertEquals("whisper-server: a job past the total cap", 503, refused.status.value)
            assertEquals(QUEUE_FULL_RETRY_AFTER_SECONDS.toString(), refused.headers["Retry-After"])
            assertEquals("{\"error\":\"the queue is full\"}", refused.bodyAsText())
        }
        assertEquals("whisper-server: the refused job leaves no row", 1L, countJobs(temp))
    }

    @Test
    fun `a full account is answered 429 with Retry-After while another account is let in`() {
        val (store, temp) = openStore(maxQueuedJobsPerAccount = 1)
        val account = AtomicLong(1L)
        val tokenCheck = FakeTokenCheck { TokenAnswer.Live(account.get()) }
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = tokenCheck).install(this) }
            assertEquals(202, client.postUpload(rawUpload(100)).status.value)
            val refused = client.postUpload(rawUpload(100))
            assertEquals("whisper-server: a job past the account cap", 429, refused.status.value)
            assertEquals(QUEUE_FULL_RETRY_AFTER_SECONDS.toString(), refused.headers["Retry-After"])
            assertEquals("{\"error\":\"this account has too many queued jobs\"}", refused.bodyAsText())
            assertEquals("whisper-server: the refused job leaves no row", 1L, countJobs(temp))
            account.set(2L)
            assertEquals("whisper-server: another account has its own cap", 202, client.postUpload(rawUpload(100)).status.value)
        }
        assertEquals(2L, countJobs(temp))
    }

    @Test
    fun `the wait a full queue asks for is inside what the phone reads`() {
        assertEquals(true, QUEUE_FULL_RETRY_AFTER_SECONDS in 1..3600)
        assertEquals(HttpStatusCode.ServiceUnavailable, queueFullStatus(QueueCap.TOTAL))
        assertEquals(HttpStatusCode.TooManyRequests, queueFullStatus(QueueCap.PER_ACCOUNT))
    }

    @Test
    fun `a Content-Length that is not one plain number is answered 400 before any part is read`() {
        val (store, temp) = openStore()
        val partReads = AtomicInteger(0)
        val values = listOf("", "abc", "-1", "+5", "5 ", "5,5", "99999999999999999999", "\u0665")
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        partReads.incrementAndGet()
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck(),
                ).install(this)
            }
            for (value in values) {
                // Content that names no length of its own, so the header set here is the one that is sent.
                // The client wraps a bare channel and reads the header as a number, so it throws on "abc".
                val response = client.post("/v1/audio/transcriptions") {
                    header("Authorization", "Bearer test-token")
                    header(HttpHeaders.ContentType, "multipart/form-data; boundary=xBOUNDARYx")
                    header(HttpHeaders.ContentLength, value)
                    setBody(object : OutgoingContent.ReadChannelContent() {
                        override fun readFrom(): ByteReadChannel = ByteReadChannel(rawUpload(100))
                    })
                }
                assertEquals("whisper-server: the status for Content-Length '$value'", 400, response.status.value)
                assertEquals("{\"error\":\"bad_content_length\"}", response.bodyAsText())
            }
        }
        assertEquals("whisper-server: no part may be read on a bad length", 0, partReads.get())
        assertEquals(0L, countJobs(temp))
    }

    /** A body of known length that also declares a Transfer-Encoding. */
    private class EncodedBody(private val body: ByteArray) : OutgoingContent.ByteArrayContent() {
        override val contentLength: Long = body.size.toLong()
        override val headers: Headers = headersOf(HttpHeaders.TransferEncoding, "chunked")
        override fun bytes(): ByteArray = body
    }

    @Test
    fun `a Transfer-Encoding header is refused with 411 before any part is read`() {
        val (store, temp) = openStore()
        val partReads = AtomicInteger(0)
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        partReads.incrementAndGet()
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck(),
                ).install(this)
            }
            val response = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer test-token")
                header(HttpHeaders.ContentType, "multipart/form-data; boundary=xBOUNDARYx")
                setBody(EncodedBody(rawUpload(100)))
            }
            assertEquals("whisper-server: the status of an encoded upload", 411, response.status.value)
            assertEquals("{\"error\":\"length_required\"}", response.bodyAsText())
        }
        assertEquals("whisper-server: the body of an encoded upload is not read", 0, partReads.get())
        assertEquals(0L, countJobs(temp))
    }

    /** An upload the framing check refuses with 411: it goes out with no Content-Length. */
    private suspend fun HttpClient.postWithoutLength(): HttpResponse =
        post("/v1/audio/transcriptions") {
            header("Authorization", "Bearer test-token")
            header(HttpHeaders.ContentType, "multipart/form-data; boundary=xBOUNDARYx")
            setBody(object : OutgoingContent.ReadChannelContent() {
                override fun readFrom(): ByteReadChannel = ByteReadChannel(rawUpload(100))
            })
        }

    @Test
    fun `a token that is not live is answered 401 before the framing headers are judged`() {
        val (store, temp) = openStore()
        val partReads = AtomicInteger(0)
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        partReads.incrementAndGet()
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck { TokenAnswer.NotLive },
                ).install(this)
            }
            val response = client.postWithoutLength()
            assertEquals("whisper-server: the token is checked first", 401, response.status.value)
            assertEquals("{\"error\":\"unauthorized\"}", response.bodyAsText())
        }
        assertEquals("whisper-server: no part may be read for a refused token", 0, partReads.get())
        assertEquals(0L, countJobs(temp))
    }

    @Test
    fun `an upload with refused framing counts against the account limit and a limited one is answered 429`() {
        val (store, temp) = openStore()
        val partReads = AtomicInteger(0)
        val limit = UserRateLimit(1, MutableClock(JobFixtures.START))
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        partReads.incrementAndGet()
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck(),
                    userLimit = limit,
                ).install(this)
            }
            assertEquals("whisper-server: inside the limit the framing is judged", 411, client.postWithoutLength().status.value)
            val limited = client.postWithoutLength()
            assertEquals("whisper-server: the account limit is checked first", 429, limited.status.value)
            assertEquals("{\"error\":\"rate limit exceeded\"}", limited.bodyAsText())
        }
        assertEquals("whisper-server: no part may be read for a limited account", 0, partReads.get())
        assertEquals(0L, countJobs(temp))
    }

    private fun assertRefused(status: Int, error: String, lengths: List<String>, encodings: List<String> = emptyList()) {
        val refusal = uploadHeaderRefusal(lengths, encodings, 10L)
        assertEquals("whisper-server: the status for $lengths and $encodings", status, refusal?.status?.value)
        assertEquals("whisper-server: the word for $lengths and $encodings", error, refusal?.error)
    }

    @Test
    fun `the header check takes exactly one plain number up to the cap`() {
        assertRefused(411, "length_required", emptyList())
        val bad = listOf("", " 5", "5 ", "abc", "-1", "+5", "5,5", "0x5", "\u0665", "9223372036854775808")
        for (value in bad) {
            assertRefused(400, "bad_content_length", listOf(value))
        }
        assertRefused(400, "bad_content_length", listOf("5", "5"))
        assertRefused(413, "payload_too_large", listOf("11"))
        assertRefused(413, "payload_too_large", listOf("9223372036854775807"))
        assertRefused(411, "length_required", listOf("5"), listOf("chunked"))
        assertRefused(411, "length_required", emptyList(), listOf("chunked"))
        assertRefused(411, "length_required", listOf("5"), listOf("identity"))
        assertNull(uploadHeaderRefusal(listOf("0"), emptyList(), 10L))
        assertNull(uploadHeaderRefusal(listOf("10"), emptyList(), 10L))
    }

    @Test
    fun `a transcription upload with no Content-Length is answered 411 before any part is read`() {
        val (store, temp) = openStore()
        val partReads = AtomicInteger(0)
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        partReads.incrementAndGet()
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck(),
                ).install(this)
            }
            // A channel body has no known length, so the request goes out with no Content-Length.
            val response = client.post("/v1/audio/transcriptions") {
                header("Authorization", "Bearer test-token")
                header(HttpHeaders.ContentType, "multipart/form-data; boundary=xBOUNDARYx")
                setBody(ByteReadChannel(rawUpload(100)))
            }
            assertEquals("whisper-server: the status of an upload with no Content-Length", 411, response.status.value)
            assertEquals("{\"error\":\"length_required\"}", response.bodyAsText())
        }
        assertEquals("whisper-server: no part may be read without a declared length", 0, partReads.get())
        assertEquals("whisper-server: an upload without a length enqueues nothing", 0L, countJobs(temp))
    }
}
