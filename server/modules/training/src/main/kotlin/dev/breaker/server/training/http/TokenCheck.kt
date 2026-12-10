package dev.breaker.server.training.http

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** The result of checking a presented token. */
internal sealed interface TokenAnswer {
    /** Live, owned by [accountId]; [kind] is "session" or "agent" as sync-api says. */
    data class Live(val accountId: Long, val kind: String) : TokenAnswer

    /** Not live (sync-api answered 401). */
    data object NotLive : TokenAnswer

    /** The check could not be made. */
    data object Unavailable : TokenAnswer
}

/** Asks sync-api whether a token is live. [use] moves a session's idle expiry; [peek] writes nothing. */
internal interface TokenCheck {
    suspend fun use(token: String): TokenAnswer
    suspend fun peek(token: String): TokenAnswer
}

/** Used when no check is wired: every authenticated call answers 503, never an owner path. */
internal object FailClosedTokenCheck : TokenCheck {
    override suspend fun use(token: String): TokenAnswer = TokenAnswer.Unavailable
    override suspend fun peek(token: String): TokenAnswer = TokenAnswer.Unavailable
}

/**
 * The token check over sync-api's internal routes (`POST /internal/v1/token/use|peek`, the same
 * ones whisper-server calls), with the service key in X-Service-Key and the token in
 * X-Presented-Token. The answer is read up to [MAX_ANSWER_BYTES]; a bigger or unparseable answer,
 * any status other than 200 and 401, a network failure and the [totalTimeout] all answer
 * Unavailable. The token and the key never reach a log or an exception text.
 */
internal class HttpTokenCheck(
    private val baseUrl: String,
    private val serviceKey: String,
    private val totalTimeout: Duration = Duration.ofSeconds(5),
) : TokenCheck {

    init {
        require(baseUrl.isNotBlank()) { "training: the sync-api address is blank" }
        require(serviceKey.isNotBlank()) { "training: the service key is blank" }
    }

    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private val accountIdRegex = Regex("\"account_id\"\\s*:\\s*(\\d{1,18})\\s*[,}]")
    private val kindRegex = Regex("\"kind\"\\s*:\\s*\"([a-z]{1,16})\"")

    override suspend fun use(token: String): TokenAnswer = check("/internal/v1/token/use", token)

    override suspend fun peek(token: String): TokenAnswer = check("/internal/v1/token/peek", token)

    private suspend fun check(path: String, token: String): TokenAnswer {
        // A real token is visible ASCII; anything else never leaves this process.
        if (token.isEmpty() || token.length > MAX_TOKEN_CHARS || token.any { it.code !in 0x21..0x7E }) {
            return TokenAnswer.NotLive
        }
        return try {
            withTimeoutOrNull(totalTimeout.toMillis()) { ask(path, token) } ?: TokenAnswer.Unavailable
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            TokenAnswer.Unavailable
        }
    }

    private suspend fun ask(path: String, token: String): TokenAnswer {
        val request = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl.trimEnd('/') + path))
            .timeout(totalTimeout)
            .header("X-Service-Key", serviceKey)
            .header("X-Presented-Token", token)
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        val response: HttpResponse<InputStream> = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).await()
        val body = response.body()
        try {
            return when (response.statusCode()) {
                200 -> {
                    val bytes = runInterruptible(Dispatchers.IO) { body.readNBytes(MAX_ANSWER_BYTES + 1) }
                    if (bytes.size > MAX_ANSWER_BYTES) return TokenAnswer.Unavailable
                    val text = String(bytes, Charsets.UTF_8)
                    val id = accountIdRegex.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return TokenAnswer.Unavailable
                    val kind = kindRegex.find(text)?.groupValues?.get(1) ?: return TokenAnswer.Unavailable
                    TokenAnswer.Live(id, kind)
                }
                401 -> TokenAnswer.NotLive
                else -> TokenAnswer.Unavailable
            }
        } finally {
            try {
                body.close()
            } catch (_: IOException) {
                // Nothing to do: the answer is already decided.
            }
        }
    }

    internal companion object {
        const val MAX_ANSWER_BYTES = 4096
        const val MAX_TOKEN_CHARS = 1024
    }
}
