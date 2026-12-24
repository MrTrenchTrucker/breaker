package dev.breaker.server.whisper.worker

import java.io.IOException
import java.net.Authenticator
import java.net.ConnectException
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.UnresolvedAddressException
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A host name that is unknown, or that the resolver refuses, reaches the forwarder as a connect error whose own
 * cause is no IOException. It is an unreachable service like a closed port. The client is a stand-in: no name is
 * looked up and no connection is opened.
 */
internal class UnresolvedNameIsUnreachableTest {

    /** Ends every call with [failure]. */
    private class EndingClient(private val failure: Throwable) : HttpClient() {
        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = CompletableFuture.failedFuture(failure)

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

    private fun failureOf(error: Throwable): ForwardOutcome.Failure {
        val outcome = runBlocking {
            withTimeout(30_000L) {
                HttpTranscriptionForwarder(DownstreamConfig(baseUrl = "http://speech.example"), EndingClient(error))
                    .forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1))
            }
        }
        assertTrue("whisper-server: the call must end in a failure, was $outcome", outcome is ForwardOutcome.Failure)
        return outcome as ForwardOutcome.Failure
    }

    private fun unresolved(): IOException =
        ConnectException().apply { initCause(UnresolvedAddressException()) }

    @Test
    fun `a name that leads to no address is an unreachable service, bare and wrapped, and is tried again`() {
        for (error in listOf(unresolved(), CompletionException(unresolved()))) {
            val failure = failureOf(error)
            assertEquals("whisper-server: the transcription service is unreachable", failure.reason)
            assertTrue("whisper-server: the name may lead somewhere at the next try", failure.retryable)
        }
    }

    @Test
    fun `an error without any connection error in it is not called unreachable`() {
        assertEquals(
            "whisper-server: the transcription request failed",
            failureOf(CompletionException(IllegalStateException("x"))).reason,
        )
    }
}
