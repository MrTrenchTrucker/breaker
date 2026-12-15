package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.jobs.SealedCopy
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// The sealed hand-off to the owner's sync-api intake. The service key goes only into the request
// header of the intake. The answer body is discarded, so only the status is ever used. Every failure
// is UNAVAILABLE, except a real cancellation, which is rethrown.
internal class HttpSealedHandOff(
    private val baseUrl: String,
    private val serviceKey: String,
    private val connectTimeout: Duration = Duration.ofSeconds(5),
    private val callTimeout: Duration = Duration.ofSeconds(30),
) : SealedHandOff {

    init {
        require(baseUrl.isNotBlank()) { "whisper-server: the sealed hand-off base URL must not be blank" }
        require(serviceKey.isNotBlank()) { "whisper-server: the sealed hand-off service key must not be blank" }
    }

    // The redirect policy is explicit: a redirect answer is never followed, so the sealed copy
    // is never posted to a location the config did not name. A 3xx answers UNAVAILABLE and the
    // outbox row is kept (the loop retries it; ADR-060).
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    override suspend fun send(copy: SealedCopy): HandOffAnswer =
        try {
            answerFor(statusOf(copy))
        } catch (failure: Exception) {
            val root = generateSequence<Throwable>(failure) { it.cause }.last()
            if (root is CancellationException) throw root
            HandOffAnswer.UNAVAILABLE
        }

    private suspend fun statusOf(copy: SealedCopy): Int {
        val request = HttpRequest.newBuilder()
            .uri(URI.create("${baseUrl.trimEnd('/')}/internal/v1/pending-sealed"))
            .timeout(callTimeout)
            .header("X-Service-Key", serviceKey)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(bodyOf(copy)))
            .build()
        return suspendCancellableCoroutine<Int> { continuation ->
            val future = client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
            future.whenComplete { response, error ->
                if (error != null) continuation.resumeWithException(error) else continuation.resume(response.statusCode())
            }
            continuation.invokeOnCancellation { future.cancel(true) }
        }
    }

    // Built fresh for each call. The three values need no JSON escaping: digits, a canonical UUID and
    // standard base64 characters only.
    private fun bodyOf(copy: SealedCopy): String =
        "{\"account_id\":${copy.accountId},\"job_id\":\"${copy.forwardId}\",\"sealed_b64\":\"${copy.sealedB64}\"}"

    private fun answerFor(status: Int): HandOffAnswer =
        when (status) {
            201 -> HandOffAnswer.DELIVERED
            200 -> HandOffAnswer.ALREADY_HELD
            409 -> HandOffAnswer.ACCOUNT_FULL
            404 -> HandOffAnswer.NO_ACCOUNT
            413 -> HandOffAnswer.TOO_LARGE
            400 -> HandOffAnswer.BAD_REQUEST
            403 -> HandOffAnswer.BAD_KEY
            else -> HandOffAnswer.UNAVAILABLE
        }
}
