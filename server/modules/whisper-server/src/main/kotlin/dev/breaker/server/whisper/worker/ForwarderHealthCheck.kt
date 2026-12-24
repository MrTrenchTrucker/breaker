package dev.breaker.server.whisper.worker

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The answers of the forwarder check: 2xx is reachable, 401 or 403 is key refused, anything else is not reachable.
 * The last two are the reasons why no service is asked and why dictations wait.
 */
enum class ForwarderHealthState(val wire: String) {
    REACHABLE("reachable"),
    KEY_REFUSED("key_refused"),
    NOT_REACHABLE("not_reachable"),
    SWITCHED_OFF("switched_off"),
    SETTING_UNKNOWN("setting_unknown"),
}

/**
 * One GET of `<forwarder base>/health`, sent with the same Authorization rule as the forwarder: the bearer
 * header only when a key is held. Many OpenAI-style services have no such path, so after a 404, and after nothing
 * else, `<forwarder base>/v1/models` is asked once with the same key and its status counts instead. A connect
 * error, a timeout, a redirect or any other status is NOT_REACHABLE, so only a 2xx answer counts as success.
 * The answer is one of the states; no URL, host, port or key is part of it.
 */
class ForwarderHealthCheck private constructor(
    private val config: DownstreamConfig,
    private val setting: ServiceSetting?,
    private val client: HttpClient,
) {
    constructor(config: DownstreamConfig) : this(
        config,
        null,
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .build(),
    )

    /** The same check for the service [setting] names at the moment of each check, instead of the config's own. */
    internal fun following(setting: ServiceSetting): ForwarderHealthCheck = ForwarderHealthCheck(config, setting, client)

    suspend fun check(): ForwarderHealthState {
        if (setting == null) return ask(config)
        return when (val answer = setting.fresh()) {
            is ServiceAnswer.Use -> ask(answer.target)
            is ServiceAnswer.SwitchedOff -> ForwarderHealthState.SWITCHED_OFF
            is ServiceAnswer.Unknown -> ForwarderHealthState.SETTING_UNKNOWN
        }
    }

    private suspend fun ask(target: DownstreamConfig): ForwarderHealthState = try {
        val health = statusOf(target, "/health")
        when (if (health == 404) statusOf(target, "/v1/models") else health) {
            in 200..299 -> ForwarderHealthState.REACHABLE
            401, 403 -> ForwarderHealthState.KEY_REFUSED
            else -> ForwarderHealthState.NOT_REACHABLE
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ForwarderHealthState.NOT_REACHABLE
    }

    /** The status of one GET; [NO_STATUS] when the address must not be called or the whole answer takes too long. */
    private suspend fun statusOf(target: DownstreamConfig, path: String): Int {
        val address = target.callAddress(path) ?: return NO_STATUS
        val builder = HttpRequest.newBuilder().uri(address).timeout(QUESTION_TIMEOUT).GET()
        target.apiKey?.takeIf { it.isNotBlank() }?.let { key -> builder.header("Authorization", "Bearer $key") }
        val request = builder.build()
        // The timeout of the request ends with the headers; the outer one also ends an answer whose body never does.
        return withTimeoutOrNull(QUESTION_TIMEOUT.toMillis()) {
            runInterruptible(Dispatchers.IO) {
                client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
            }
        } ?: NO_STATUS
    }

    private companion object {
        val QUESTION_TIMEOUT: Duration = Duration.ofSeconds(2)
        const val NO_STATUS: Int = 0
    }
}
