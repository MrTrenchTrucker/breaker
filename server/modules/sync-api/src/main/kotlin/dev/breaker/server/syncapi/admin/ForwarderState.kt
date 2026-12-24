package dev.breaker.server.syncapi.admin

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * The states of the forwarder check, as the admin test route and the status route report them. SWITCHED_OFF:
 * the admin has switched the saved service off. SETTING_UNKNOWN: whisper-server got no answer about the saved
 * service, so it sends audio nowhere.
 */
internal enum class ForwarderState(val wire: String) {
    REACHABLE("reachable"),
    KEY_REFUSED("key_refused"),
    NOT_REACHABLE("not_reachable"),
    SWITCHED_OFF("switched_off"),
    SETTING_UNKNOWN("setting_unknown"),
}

/**
 * The URL of the forwarder check: the configured whisper-server health URL with `/forwarder` appended,
 * when the configured URL is a health path. A blank URL, or any other path, gives null and no call is made.
 * The admin never supplies this URL.
 */
internal fun forwarderHealthUrl(whisperHealthUrl: String): String? {
    val trimmed = whisperHealthUrl.trim().trimEnd('/')
    return if (trimmed.endsWith("/health")) "$trimmed/forwarder" else null
}

/**
 * Maps whisper-server's answer to a state. Only HTTP 200 with one of these exact bodies counts as a
 * state; every other status line, and every other body, is NOT_REACHABLE.
 */
internal fun forwarderStateOf(statusCode: Int, body: String): ForwarderState = when {
    statusCode != 200 -> ForwarderState.NOT_REACHABLE
    body == """{"forwarder":"reachable"}""" -> ForwarderState.REACHABLE
    body == """{"forwarder":"key_refused"}""" -> ForwarderState.KEY_REFUSED
    body == """{"forwarder":"switched_off"}""" -> ForwarderState.SWITCHED_OFF
    body == """{"forwarder":"setting_unknown"}""" -> ForwarderState.SETTING_UNKNOWN
    else -> ForwarderState.NOT_REACHABLE
}

/**
 * One GET of the forwarder check on whisper-server: 1 second to connect, 8 seconds for the whole answer,
 * no redirect followed. The request carries no credential and no address of its own.
 * whisper-server needs up to 6 seconds: 2 to read the saved setting, 2 for /health and 2 for /v1/models.
 * A shorter wait here would call a slow but good service not reachable. A caller that waits for less can
 * cancel: the blocking send is interrupted then, so the caller does not sit out the 8 seconds.
 */
internal suspend fun probeForwarder(url: String): ForwarderState = runInterruptible(Dispatchers.IO) {
    val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(1))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()
    val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).GET().build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
    forwarderStateOf(response.statusCode(), response.body())
}
