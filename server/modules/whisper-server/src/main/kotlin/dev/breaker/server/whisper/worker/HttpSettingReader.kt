package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.http.boundedBody
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Asks sync-api for the saved transcription service. Only a 200 whose body says `"saved":false` is "nothing
 * saved": a 404 can also come from a wrong address or from a sync-api without this route, and reading it as
 * "nothing saved" would send audio to the environment's service behind the admin's back. The answer holds the key
 * of the speech service, so no redirect is followed and no proxy is used.
 */
internal class HttpSettingReader(
    private val baseUrl: String,
    private val serviceKey: String,
) : SettingReader {

    init {
        require(baseUrl.isNotBlank()) { "whisper-server: the sync-api base URL must not be blank" }
        require(serviceKey.isNotBlank()) { "whisper-server: the sync-api service key must not be blank" }
    }

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(HttpClient.Builder.NO_PROXY)
        .version(HttpClient.Version.HTTP_1_1)
        .build()

    override suspend fun read(): StoredSetting = try {
        val response = ask()
        val body = response.body()
        if (response.statusCode() != 200 || body == null) StoredSetting.NoAnswer else settingOf(String(body, Charsets.UTF_8))
    } catch (failure: Exception) {
        // A stop of the caller is passed on. Every other failure is one and the same: no answer.
        currentCoroutineContext().ensureActive()
        StoredSetting.NoAnswer
    }

    private suspend fun ask(): HttpResponse<ByteArray?> {
        // The timeout of the request ends with the headers, so the body has the same deadline of its own.
        val deadlineNanos = System.nanoTime() + TOTAL_TIMEOUT.toNanos()
        val request = HttpRequest.newBuilder()
            .uri(URI.create("${baseUrl.trimEnd('/')}/internal/v1/transcription-service"))
            .timeout(TOTAL_TIMEOUT)
            .header("X-Service-Key", serviceKey)
            .GET()
            .build()
        return suspendCancellableCoroutine { continuation ->
            val future = client.sendAsync(request, boundedBody(MAX_ANSWER_BYTES, deadlineNanos))
                .orTimeout(TOTAL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            future.whenComplete { response, error ->
                if (error != null) continuation.resumeWithException(error) else continuation.resume(response)
            }
            continuation.invokeOnCancellation { future.cancel(true) }
        }
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(1)
        val TOTAL_TIMEOUT: Duration = Duration.ofSeconds(2)

        // Room for the longest address and key sync-api takes, with every character written as an escape.
        const val MAX_ANSWER_BYTES: Int = 16_384
    }
}

/** The setting in [answer]; an answer that is not one whole object with every member it needs is no answer. */
internal fun settingOf(answer: String): StoredSetting {
    val text = answer.trim()
    val end = TranscriptionResponse.skipValue(text, 0)
    val members = TranscriptionResponse.fields(text, 0)
    if (members == null || end != text.length) return StoredSetting.NoAnswer
    return when (wordAt(text, members["saved"])) {
        "false" -> StoredSetting.NothingSaved
        "true" -> savedIn(text, members)
        else -> StoredSetting.NoAnswer
    }
}

private fun savedIn(text: String, members: Map<String, Int>): StoredSetting {
    val baseUrl = textAt(text, members["base_url"])
    val enabled = wordAt(text, members["enabled"])
    val apiKey = textAt(text, members["api_key"])
    if (baseUrl.isNullOrBlank() || (enabled != "true" && enabled != "false")) return StoredSetting.NoAnswer
    // No key is said with null. A key that is missing or no text is an answer that cannot be trusted.
    if (apiKey == null && wordAt(text, members["api_key"]) != "null") return StoredSetting.NoAnswer
    return StoredSetting.Saved(baseUrl, enabled == "true", apiKey)
}

/** The text of the string that starts at [at], or null when no string starts there. */
private fun textAt(text: String, at: Int?): String? =
    if (at == null) null else TranscriptionResponse.readString(text, at)?.first

/** The characters of the value that starts at [at], as they stand in the answer. */
private fun wordAt(text: String, at: Int?): String? {
    if (at == null) return null
    val end = TranscriptionResponse.skipValue(text, at) ?: return null
    return text.substring(at, end).trim()
}
