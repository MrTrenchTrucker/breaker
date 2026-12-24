package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.json.escapeJsonString
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.nio.ByteBuffer
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow
import java.util.concurrent.CompletableFuture

/**
 * One transcription service: where it is, its key, and how it is asked. [checked] is true for the address an admin
 * saved on the page: it is guarded before each call (see [callAddress]). The environment's address is not, because
 * whoever writes that line owns the machine.
 */
data class DownstreamConfig(
    val baseUrl: String,
    val apiKey: String? = null,
    val model: String = "whisper-1",
    val connectTimeout: Duration = Duration.ofSeconds(10),
    val requestTimeout: Duration = Duration.ofSeconds(60),
    val wordTimestamps: Boolean = false,
    val checked: Boolean = false,
) {
    override fun toString(): String =
        "DownstreamConfig(baseUrl=$baseUrl, apiKey=" +
        "${if (apiKey == null) "null" else "<redacted>"}" +
        ", model=$model, connectTimeout=$connectTimeout, requestTimeout=$requestTimeout)"
}

internal const val MAX_FORWARDER_RESPONSE_BYTES: Int = 1024 * 1024

// How far a chain of causes is read. The chains of java.net.http are a few links long; the bound ends a chain
// that leads back to itself.
private const val MAX_CAUSES: Int = 16

private fun causesOf(error: Throwable): List<Throwable> =
    generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()

// A connect timeout is a kind of HttpTimeoutException, but the service never got the job then, so another call
// may reach it. After a request timeout the service is busy with the first call. The timeout can stand anywhere
// in the chain: an error that surfaces after it is attached as its cause.
private fun isRequestTimeout(error: Throwable): Boolean {
    val causes = causesOf(error)
    return causes.any { it is java.net.http.HttpTimeoutException } &&
        causes.none { it is java.net.http.HttpConnectTimeoutException }
}

private val USABLE_FORWARD_LANGUAGE = Regex("^[a-z]{2,3}$")

// Private size-limited body subscriber that cancels subscription once the response
// would exceed MAX_FORWARDER_RESPONSE_BYTES.
private class LimitedBodySubscriber(private val limit: Int) : HttpResponse.BodySubscriber<ByteArray?> {
    private val future = CompletableFuture<ByteArray?>()
    private val stream = ByteArrayOutputStream()
    private var subscription: Flow.Subscription? = null
    private var over = false

    override fun getBody(): CompletionStage<ByteArray?> = future

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        subscription.request(Long.MAX_VALUE)
    }

    override fun onNext(buffers: List<ByteBuffer>) {
        if (over) return
        for (buffer in buffers) {
            val size = buffer.remaining()
            if (stream.size() + size > limit) {
                over = true
                subscription?.cancel()
                future.complete(null)
                return
            }
            val bytes = ByteArray(size)
            buffer.get(bytes)
            stream.write(bytes, 0, size)
        }
    }

    override fun onError(throwable: Throwable) {
        if (!over) future.completeExceptionally(throwable)
    }

    override fun onComplete() {
        if (!over) future.complete(stream.toByteArray())
    }
}

// Single-attempt: QueueWorker owns retry logic. A request that names a target is sent there; the config is for the
// others. No redirect is followed and no proxy is used: either would send the audio and the key to an address that
// nobody checked.
class HttpTranscriptionForwarder(
    private val config: DownstreamConfig,
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(config.connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(HttpClient.Builder.NO_PROXY)
        .version(HttpClient.Version.HTTP_1_1)
        .build(),
) : TranscriptionForwarder {

    private val limitedBody = HttpResponse.BodyHandler<ByteArray?> {
        LimitedBodySubscriber(MAX_FORWARDER_RESPONSE_BYTES)
    }

    override suspend fun forward(request: ForwardRequest): ForwardOutcome {
        if (request.audio.isEmpty()) return ForwardOutcome.Failure("whisper-server: the audio is empty")
        // The store only ever holds 2 or 3 lower-case letters; anything else must never reach the
        // multipart body, where a line break could forge another part.
        if (request.language != null && !USABLE_FORWARD_LANGUAGE.matches(request.language)) {
            return ForwardOutcome.Failure("whisper-server: the job language is not usable")
        }
        val config = request.target ?: this.config
        return try {
            val address = config.callAddress("/v1/audio/transcriptions") ?: return unreachable()
            val response = sendAsync(httpRequest(config, address, request))
            handleResponse(config, response)
        } catch (e: IllegalArgumentException) {
            // The address or the key cannot stand in a request. The exception text would hold them.
            ForwardOutcome.Failure("whisper-server: the address or the key of the transcription service cannot be used")
        } catch (e: java.net.http.HttpTimeoutException) {
            timedOut(e)
        } catch (e: java.io.IOException) {
            if (isRequestTimeout(e)) timedOut(e) else unreachable()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            ForwardOutcome.Failure("whisper-server: the transcription request was interrupted")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val causes = causesOf(e)
            val root = causes.last()
            when {
                isRequestTimeout(e) -> timedOut(e)
                root is kotlinx.coroutines.CancellationException -> throw root
                root is java.net.http.HttpTimeoutException -> timedOut(e)
                // A name that is unknown or refused ends in an error that is no IOException, below one that is.
                causes.any { it is java.io.IOException } -> unreachable()
                else -> ForwardOutcome.Failure("whisper-server: the transcription request failed")
            }
        }
    }

    private fun httpRequest(config: DownstreamConfig, address: URI, request: ForwardRequest): HttpRequest {
        val boundary = "----Breaker${UUID.randomUUID()}"
        val body = buildMultipartBody(config, boundary, request.audio, request.language)
        val requestBuilder = HttpRequest.newBuilder()
            .uri(address)
            .timeout(config.requestTimeout)
            .header("Content-Type", "multipart/form-data; boundary=$boundary")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        config.apiKey?.takeIf { it.isNotBlank() }?.let { key -> requestBuilder.header("Authorization", "Bearer $key") }
        return requestBuilder.build()
    }

    private fun timedOut(error: Throwable): ForwardOutcome.Failure =
        ForwardOutcome.Failure("whisper-server: the transcription service timed out", retryable = !isRequestTimeout(error))

    private fun unreachable(): ForwardOutcome.Failure =
        ForwardOutcome.Failure("whisper-server: the transcription service is unreachable")

    private fun handleResponse(config: DownstreamConfig, response: HttpResponse<ByteArray?>): ForwardOutcome {
        val statusCode = response.statusCode()
        if (statusCode !in 200..299) {
            return ForwardOutcome.Failure("whisper-server: the transcription service returned HTTP $statusCode")
        }
        val contentType = response.headers().firstValue("Content-Type").orElse("")
        if (!contentType.lowercase().contains("application/json")) {
            return ForwardOutcome.Failure("whisper-server: the transcription service returned an unexpected content type")
        }
        val bodyBytes = response.body() ?: return ForwardOutcome.Failure("whisper-server: the transcription service returned a response larger than the limit")
        val responseBody = String(bodyBytes, Charsets.UTF_8)
        if (responseBody.isBlank()) {
            return ForwardOutcome.Failure("whisper-server: the transcription service returned an empty response")
        }
        val parsed = TranscriptionResponse.parse(responseBody)
        if (parsed == null) {
            return ForwardOutcome.Failure("whisper-server: the transcription service returned an unreadable response")
        }
        val resultJson = buildString {
            append("{\"text\":")
            append(escapeJsonString(parsed.text))
            append(",\"segments\":[")
            parsed.segments.forEachIndexed { i, seg ->
                if (i > 0) append(",")
                append("{\"start\":${seg.start},\"end\":${seg.end},\"text\":")
                append(escapeJsonString(seg.text))
                append("}")
            }
            append("]")
            if (config.wordTimestamps && parsed.words.isNotEmpty()) {
                append(",\"words\":[")
                parsed.words.forEachIndexed { i, word ->
                    if (i > 0) append(",")
                    append("{\"word\":")
                    append(escapeJsonString(word.word))
                    append(",\"start\":${word.start},\"end\":${word.end}}")
                }
                append("]")
            }
            append(",\"language\":")
            append(escapeJsonString(parsed.language ?: ""))
            append("}")
        }
        return ForwardOutcome.Success(resultJson, parsed.text, sealedCopyDurationMs(parsed.durationSeconds, parsed.segments))
    }

    private suspend fun sendAsync(request: HttpRequest): HttpResponse<ByteArray?> =
        suspendCancellableCoroutine { continuation ->
            val future = client.sendAsync(request, limitedBody)
            future.whenComplete { response, error ->
                if (error != null) continuation.resumeWithException(error) else continuation.resume(response)
            }
            continuation.invokeOnCancellation { future.cancel(true) }
        }

    private fun buildMultipartBody(config: DownstreamConfig, boundary: String, audio: ByteArray, language: String?): ByteArray {
        val output = ByteArrayOutputStream()
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write("--$boundary\r\n")
        writer.write("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n")
        writer.write("Content-Type: audio/wav\r\n")
        writer.write("\r\n")
        writer.flush()
        output.write(audio)
        writer.write("\r\n")
        writer.write("--$boundary\r\n")
        writer.write("Content-Disposition: form-data; name=\"model\"\r\n")
        writer.write("\r\n")
        writer.write(config.model)
        writer.write("\r\n")
        writer.write("--$boundary\r\n")
        writer.write("Content-Disposition: form-data; name=\"response_format\"\r\n")
        writer.write("\r\n")
        writer.write("verbose_json\r\n")
        // Only when the caller asked for a language: without the part the service detects it.
        if (language != null) {
            writer.write("--$boundary\r\n")
            writer.write("Content-Disposition: form-data; name=\"language\"\r\n")
            writer.write("\r\n")
            writer.write(language)
            writer.write("\r\n")
        }
        if (config.wordTimestamps) {
            writer.write("--$boundary\r\n")
            writer.write("Content-Disposition: form-data; name=\"timestamp_granularities[]\"\r\n")
            writer.write("\r\n")
            writer.write("word\r\n")
        }
        writer.write("--$boundary--\r\n")
        writer.flush()
        return output.toByteArray()
    }
}
