package dev.breaker.server.syncapi.accountdelete

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

internal const val ERASED_BODY = """{"status":"erased"}"""

/** Asks one server part to erase what it holds for an account. True only when it says that all of it is gone. */
internal fun interface PartEraser {
    suspend fun erase(accountId: Long, gone: Boolean): Boolean
}

/**
 * The call to `/internal/v1/account-erase` of one server part. The call can be repeated, so it is tried
 * [tries] times. A null [url] means there is no address to ask, which is the same as no answer.
 */
internal class EraseClient(
    private val url: String?,
    private val serviceKey: String,
    private val tries: Int = 3,
    connect: Duration = Duration.ofSeconds(1),
    private val whole: Duration = Duration.ofSeconds(3),
    private val pause: Duration = Duration.ofMillis(500),
) : PartEraser {
    // No redirects and no proxy: the service key goes to the configured address and nowhere else.
    private val client: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(connect)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .build()
    }

    override suspend fun erase(accountId: Long, gone: Boolean): Boolean {
        val target = url ?: return false
        // Without the key the call would be refused, and a part is never asked without it.
        if (serviceKey.isBlank()) return false
        for (attempt in 1..tries) {
            if (attempt > 1) delay(pause.toMillis())
            if (askOnce(target, accountId, gone)) return true
        }
        return false
    }

    // The outer time limit covers the whole answer: the request's own limit ends once the headers are there.
    private suspend fun askOnce(target: String, accountId: Long, gone: Boolean): Boolean =
        try {
            withTimeoutOrNull(whole.toMillis()) {
                runInterruptible(Dispatchers.IO) { send(target, accountId, gone) }
            } == true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }

    private fun send(target: String, accountId: Long, gone: Boolean): Boolean {
        val request = eraseRequest(target, serviceKey, accountId, gone)
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        return response.statusCode() == 200 && response.body() == ERASED_BODY
    }
}

/** The request of `/internal/v1/account-erase`. */
internal fun eraseRequest(target: String, serviceKey: String, accountId: Long, gone: Boolean): HttpRequest =
    HttpRequest.newBuilder(URI.create(target))
        .header("X-Service-Key", serviceKey)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("""{"account_id":$accountId,"gone":$gone}"""))
        .build()
