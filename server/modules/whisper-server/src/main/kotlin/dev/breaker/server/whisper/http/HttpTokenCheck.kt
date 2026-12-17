package dev.breaker.server.whisper.http

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.text.Regex

internal class HttpTokenCheck(
    private val baseUrl: String,
    private val serviceKey: String,
    private val connectTimeout: Duration = Duration.ofSeconds(3),
    private val totalTimeout: Duration = Duration.ofSeconds(5),
) : TokenCheck {

    init {
        require(baseUrl.isNotBlank()) { "baseUrl must not be blank" }
        require(serviceKey.isNotBlank()) { "serviceKey must not be blank" }
    }

    // The redirect policy is explicit: a 3xx answer is never followed, so the token and the key are never sent to a second address.
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private val accountIdRegex = Regex("\"account_id\"\\s*:\\s*(\\d{1,18})\\s*[,}]")
    private val boxPubkeyRegex = Regex("\"box_pubkey\"\\s*:\\s*\"([^\"]+)\"")

    override suspend fun use(token: String): TokenAnswer =
        check("/internal/v1/token/use", token)

    override suspend fun peek(token: String): TokenAnswer =
        check("/internal/v1/token/peek", token)

    internal companion object {
        internal const val MAX_TOKEN_ANSWER_BYTES: Int = 4096
    }

    private suspend fun check(path: String, token: String): TokenAnswer {
        // A real token is visible ASCII. The JDK refuses any other header value, so such a token never leaves this process.
        if (token.isEmpty() || token.any { it.code !in 0x21..0x7E }) return TokenAnswer.NotLive
        return withContext(Dispatchers.IO) {
            try {
                val deadlineNanos = System.nanoTime() + totalTimeout.toNanos()
                val request = HttpRequest.newBuilder()
                    .uri(URI.create("${baseUrl.trimEnd('/')}$path"))
                    .timeout(totalTimeout)
                    .header("X-Service-Key", serviceKey)
                    .header("X-Presented-Token", token)
                    .POST(BodyPublishers.noBody())
                    .build()
                val response = sendAsync(request, deadlineNanos)
                when (response.statusCode()) {
                    200 -> {
                        val bodyBytes = response.body() ?: return@withContext TokenAnswer.Unavailable
                        val body = if (bodyBytes.size > MAX_TOKEN_ANSWER_BYTES) {
                            null
                        } else {
                            String(bodyBytes, Charsets.UTF_8)
                        }
                        val match = body?.let { accountIdRegex.find(it) }
                            ?: return@withContext TokenAnswer.Unavailable
                        // An account id of 0 is no account: it is refused like an unreadable id.
                        val accountId = match.groupValues[1].toLong()
                        if (accountId < 1) return@withContext TokenAnswer.Unavailable
                        // The kind must be a string member of the top-level object, and only "session" or "agent" is accepted.
                        // A missing, empty, other or differently cased kind, or one found only inside another member, is refused.
                        val kind: String = body?.let { topLevelString(it, "kind") }
                            ?: return@withContext TokenAnswer.Unavailable
                        if (kind != "session" && kind != "agent") return@withContext TokenAnswer.Unavailable
                        val boxPubkey = body?.let { boxPubkeyRegex.find(it) }?.groupValues?.get(1)?.takeIf { isBoxPubkey(it) }
                        TokenAnswer.Live(accountId, kind, boxPubkey)
                    }
                    401 -> TokenAnswer.NotLive
                    else -> TokenAnswer.Unavailable
                }
            } catch (e: IOException) {
                TokenAnswer.Unavailable
            } catch (e: Exception) {
                val root = generateSequence<Throwable>(e) { it.cause }.last()
                if (root is kotlinx.coroutines.CancellationException) throw root
                TokenAnswer.Unavailable
            }
        }
    }

    private suspend fun sendAsync(request: HttpRequest, deadlineNanos: Long): HttpResponse<ByteArray?> =
        suspendCancellableCoroutine { continuation ->
            val future = client.sendAsync(request, boundedBody(MAX_TOKEN_ANSWER_BYTES, deadlineNanos))
                .orTimeout(totalTimeout.toMillis(), TimeUnit.MILLISECONDS)
            future.whenComplete { response, error ->
                if (error != null) continuation.resumeWithException(error) else continuation.resume(response)
            }
            continuation.invokeOnCancellation { future.cancel(true) }
        }
}

private const val BOX_PUBKEY_BYTES = 32

// A box public key is exactly 32 bytes of standard base64; any other text is no key.
private fun isBoxPubkey(text: String): Boolean =
    try {
        Base64.getDecoder().decode(text).size == BOX_PUBKEY_BYTES
    } catch (_: IllegalArgumentException) {
        false
    }

// The text of the string member `name` of the top-level object. It is null when there is no such member, when the
// name is given more than once, or when its value is not a string. A name inside a string, or a member of a nested
// object or array, is not read.
private fun topLevelString(body: String, name: String): String? {
    var depth = 0
    var found = 0
    var value: String? = null
    var i = 0
    while (i < body.length) {
        when (body[i]) {
            '{', '[' -> depth++
            '}', ']' -> depth--
            '"' -> {
                val close = closingQuote(body, i)
                if (close < 0) return null
                if (depth == 1 && body.substring(i + 1, close) == name) {
                    found++
                    value = stringValueAfter(body, close + 1)
                }
                i = close
            }
        }
        i++
    }
    return if (found == 1) value else null
}

// The string value that follows a key as a colon and then a string, white space allowed; null when either is missing.
private fun stringValueAfter(body: String, from: Int): String? {
    var i = skipSpaces(body, from)
    if (i >= body.length || body[i] != ':') return null
    i = skipSpaces(body, i + 1)
    if (i >= body.length || body[i] != '"') return null
    val close = closingQuote(body, i)
    return if (close < 0) null else body.substring(i + 1, close)
}

private fun skipSpaces(body: String, from: Int): Int {
    var i = from
    while (i < body.length && body[i].isWhitespace()) i++
    return i
}

// The index of the quote that closes the string opened at `open`, or -1 when the string never closes.
// A backslash skips the character after it, so an escaped quote does not close the string.
private fun closingQuote(body: String, open: Int): Int {
    var i = open + 1
    while (i < body.length) {
        if (body[i] == '\\') {
            i += 2
        } else if (body[i] == '"') {
            return i
        } else {
            i++
        }
    }
    return -1
}
