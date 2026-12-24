package dev.breaker.server.syncapi.accountdelete

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.UnresolvedAddressException
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

private val TRY_CONNECT: Duration = Duration.ofMillis(800)
private val TRY_WHOLE: Duration = Duration.ofMillis(1000)

/** What one try at a training server that should not be running found. */
internal enum class Tried { NOBODY, ERASED, REFUSED }

internal fun interface OneTry {
    suspend fun tryErase(accountId: Long, gone: Boolean): Tried
}

/**
 * Training is said to be off and never used. A training server that somebody started by hand would hold
 * recordings that nobody would remove, so the erase call is made to its address, once, with one second for
 * all of it. Only "nobody listens" and a whole 200 let a delete go on; in doubt it is refused, and so it is
 * without an address or a key.
 */
internal class TrainingTry(
    private val url: String?,
    private val serviceKey: String,
    private val send: (HttpRequest) -> Pair<Int, String> = sendWithin(TRY_CONNECT),
    private val whole: Duration = TRY_WHOLE,
) : OneTry {
    override suspend fun tryErase(accountId: Long, gone: Boolean): Tried {
        // Not https: the connect limit covers the TLS handshake too, so a server that is there could count as none.
        val target = url?.takeUnless { it.startsWith("https:", ignoreCase = true) } ?: return Tried.REFUSED
        if (serviceKey.isBlank()) return Tried.REFUSED
        return try {
            withTimeoutOrNull(whole.toMillis()) {
                runInterruptible(Dispatchers.IO) {
                    val (status, body) = send(eraseRequest(target, serviceKey, accountId, gone))
                    if (status == 200 && body == ERASED_BODY) Tried.ERASED else Tried.REFUSED
                }
            } ?: Tried.REFUSED
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            if (nobodyListens(failure)) Tried.NOBODY else Tried.REFUSED
        }
    }
}

private fun sendWithin(connect: Duration): (HttpRequest) -> Pair<Int, String> {
    val client = HttpClient.newBuilder()
        .connectTimeout(connect)
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(HttpClient.Builder.NO_PROXY)
        .version(HttpClient.Version.HTTP_1_1)
        .build()
    return { request ->
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        response.statusCode() to response.body()
    }
}

/**
 * Whether a failed call shows that no connection was made at all. A connection that was made and then broke
 * is not one of these. A connect that reaches its limit counts: a server that is not there often ends so.
 */
internal fun nobodyListens(failure: Throwable): Boolean {
    val causes = generateSequence(failure) { it.cause }.take(8).toList()
    return when {
        // The client puts a ConnectException inside this one, so it is decided first.
        failure is HttpConnectTimeoutException -> true
        causes.any { it is UnresolvedAddressException } -> true
        causes.any { it is NoRouteToHostException } -> true
        causes.any { it is ConnectException } -> true
        else -> false
    }
}
