package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.MutableClock
import java.io.IOException
import java.net.Authenticator
import java.net.ConnectException
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A connect timeout is a kind of request timeout in java.net.http, but it means the service never got the
 * job, so another call is worth its wait. Both arrive bare or inside a CompletionException, and the forwarder
 * reads the two forms in two places, so each kind is checked in each form. A timeout can also carry the error
 * that surfaced after it, or be carried by one; it stays a timeout. The client is a stand-in: no connection
 * is opened.
 */
internal class ConnectTimeoutIsRetriedTest : TempDatabaseTest() {

    /** Ends every call with [failure] and counts the calls. */
    private class FailingClient(private val failure: () -> Throwable) : HttpClient() {
        var calls: Int = 0
            private set

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> {
            calls += 1
            return CompletableFuture.failedFuture(failure())
        }

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> = sendAsync(request, responseBodyHandler)

        override fun <T> send(request: HttpRequest, responseBodyHandler: HttpResponse.BodyHandler<T>): HttpResponse<T> =
            throw UnsupportedOperationException("whisper-server test helper: only sendAsync is answered")

        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()
        override fun connectTimeout(): Optional<Duration> = Optional.empty()
        override fun followRedirects(): HttpClient.Redirect = HttpClient.Redirect.NEVER
        override fun proxy(): Optional<ProxySelector> = Optional.empty()
        override fun sslContext(): SSLContext = SSLContext.getDefault()
        override fun sslParameters(): SSLParameters = SSLParameters()
        override fun authenticator(): Optional<Authenticator> = Optional.empty()
        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
        override fun executor(): Optional<Executor> = Optional.empty()
    }

    /** Runs one job against a client whose every call ends with [failure]; checks the calls, the pauses and the text. */
    private fun assertJob(calls: Int, error: String, failure: () -> Throwable): Unit = WorkerFixtures.runBounded {
        val client = FailingClient(failure)
        val temp = openTemp()
        val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val pause = RecordingPause()
        val forwarder = HttpTranscriptionForwarder(DownstreamConfig(baseUrl = "http://speech.example"), client)
        store.enqueue(1L, JobFixtures.audio(1))

        assertTrue("whisper-server: runOnce must report that it handled the job", QueueWorker(store, forwarder, pause).runOnce())

        assertEquals("whisper-server: the number of calls", calls, client.calls)
        assertEquals("whisper-server: one pause between two calls", calls - 1, pause.durations.size)
        val row = WorkerFixtures.rawJob(temp.db, 1L)
        assertEquals("whisper-server: the job must end failed", "failed", row.status)
        assertEquals("whisper-server: the stored error", error, row.error)
    }

    @Test
    fun `a connect timeout is tried four times`() {
        assertJob(4, "failed after 4 attempts: $TIMED_OUT") { HttpConnectTimeoutException("connect") }
    }

    @Test
    fun `a wrapped connect timeout is tried four times`() {
        assertJob(4, "failed after 4 attempts: $TIMED_OUT") {
            CompletionException(HttpConnectTimeoutException("connect"))
        }
    }

    @Test
    fun `a wrapped connect timeout that carries its connect error is tried four times`() {
        assertJob(4, "failed after 4 attempts: whisper-server: the transcription service is unreachable") {
            CompletionException(HttpConnectTimeoutException("connect").apply { initCause(ConnectException("connect")) })
        }
    }

    @Test
    fun `a request timeout is tried once`() {
        assertJob(1, "failed after 1 attempt: $TIMED_OUT") { HttpTimeoutException("request") }
    }

    @Test
    fun `a wrapped request timeout is tried once`() {
        assertJob(1, "failed after 1 attempt: $TIMED_OUT") { CompletionException(HttpTimeoutException("request")) }
    }

    @Test
    fun `a request timeout that carries another error is tried once`() {
        assertJob(1, "failed after 1 attempt: $TIMED_OUT") {
            HttpTimeoutException("request").apply { initCause(IOException("closed")) }
        }
    }

    @Test
    fun `a wrapped request timeout that carries another error is tried once`() {
        assertJob(1, "failed after 1 attempt: $TIMED_OUT") {
            CompletionException(HttpTimeoutException("request").apply { initCause(IOException("closed")) })
        }
    }

    @Test
    fun `an error that carries a request timeout is tried once`() {
        assertJob(1, "failed after 1 attempt: $TIMED_OUT") { IOException("closed", HttpTimeoutException("request")) }
    }

    @Test
    fun `an error that carries a connect timeout is tried four times`() {
        assertJob(4, "failed after 4 attempts: whisper-server: the transcription service is unreachable") {
            IOException("closed", HttpConnectTimeoutException("connect"))
        }
    }

    private companion object {
        const val TIMED_OUT = "whisper-server: the transcription service timed out"
    }
}
