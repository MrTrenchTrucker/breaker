package dev.breaker.server.whisper.worker

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The three answers of the forwarder check: 2xx is reachable, 401 or 403 is key refused, anything else is not reachable. */
enum class ForwarderHealthState(val wire: String) {
    REACHABLE("reachable"),
    KEY_REFUSED("key_refused"),
    NOT_REACHABLE("not_reachable"),
}

/**
 * One GET of `<forwarder base>/health`, sent with the same Authorization rule as the forwarder: the bearer
 * header only when a key is held. A connect error, a timeout, a redirect or any other status is NOT_REACHABLE,
 * so only a 2xx answer counts as success. The answer is one of three states; no URL, host, port or key is part of it.
 */
class ForwarderHealthCheck(private val config: DownstreamConfig) {

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(1))
        .followRedirects(HttpClient.Redirect.NEVER)
        .version(HttpClient.Version.HTTP_1_1)
        .build()

    suspend fun check(): ForwarderHealthState = try {
        val statusCode = withContext(Dispatchers.IO) {
            client.send(request(), HttpResponse.BodyHandlers.discarding()).statusCode()
        }
        when (statusCode) {
            in 200..299 -> ForwarderHealthState.REACHABLE
            401, 403 -> ForwarderHealthState.KEY_REFUSED
            else -> ForwarderHealthState.NOT_REACHABLE
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ForwarderHealthState.NOT_REACHABLE
    }

    private fun request(): HttpRequest {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create("${config.baseUrl.trimEnd('/')}/health"))
            .timeout(Duration.ofSeconds(2))
            .GET()
        config.apiKey?.takeIf { it.isNotBlank() }?.let { key -> builder.header("Authorization", "Bearer $key") }
        return builder.build()
    }
}
