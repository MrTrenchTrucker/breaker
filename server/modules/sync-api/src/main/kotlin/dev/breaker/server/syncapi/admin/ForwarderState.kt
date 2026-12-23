package dev.breaker.server.syncapi.admin

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The three states of the forwarder check, as the admin test route reports them. */
internal enum class ForwarderState(val wire: String) {
    REACHABLE("reachable"),
    KEY_REFUSED("key_refused"),
    NOT_REACHABLE("not_reachable"),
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
 * Maps whisper-server's answer to a state. Only HTTP 200 with one of the two exact bodies counts as a
 * state; every other status line, and every other body, is NOT_REACHABLE.
 */
internal fun forwarderStateOf(statusCode: Int, body: String): ForwarderState = when {
    statusCode != 200 -> ForwarderState.NOT_REACHABLE
    body == """{"forwarder":"reachable"}""" -> ForwarderState.REACHABLE
    body == """{"forwarder":"key_refused"}""" -> ForwarderState.KEY_REFUSED
    else -> ForwarderState.NOT_REACHABLE
}

/**
 * One GET of the forwarder check on whisper-server: 1 second to connect, 4 seconds for the whole answer,
 * no redirect followed. The request carries no credential and no address of its own.
 */
internal suspend fun probeForwarder(url: String): ForwarderState = withContext(Dispatchers.IO) {
    val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(1))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()
    val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(4)).GET().build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
    forwarderStateOf(response.statusCode(), response.body())
}
