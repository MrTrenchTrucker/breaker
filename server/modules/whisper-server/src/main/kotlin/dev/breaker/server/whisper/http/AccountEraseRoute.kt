package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.jobs.JobStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.readBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray

private const val MAX_ERASE_BODY_BYTES: Long = 4096
private const val ACCOUNT_ID = "account_id"
private const val GONE = "gone"

// The body is exactly the two members, in either order, with no other text around them.
private const val SPACE = "[ \\t\\r\\n]*"
private const val ID_MEMBER = "\"$ACCOUNT_ID\"$SPACE:$SPACE([1-9][0-9]{0,18})"
private const val GONE_MEMBER = "\"$GONE\"$SPACE:$SPACE(true|false)"
private const val COMMA = "$SPACE,$SPACE"
private val ERASE_BODY = Regex(
    "$SPACE\\{$SPACE(?:$ID_MEMBER$COMMA$GONE_MEMBER|$GONE_MEMBER$COMMA$ID_MEMBER)$SPACE\\}$SPACE",
)

private class EraseOrder(val accountId: Long, val forGood: Boolean)

private fun parseOrder(body: String): EraseOrder? {
    val match = ERASE_BODY.matchEntire(body) ?: return null
    val (idFirst, goneSecond, goneFirst, idSecond) = match.destructured
    val accountId = (idFirst + idSecond).toLongOrNull() ?: return null
    return EraseOrder(accountId, (goneSecond + goneFirst) == "true")
}

/**
 * The internal call of sync-api that erases an account here. The proxy does not publish it. The service key is
 * compared first, in constant time, before any of the body is read. No line is logged.
 *
 * The route is always there. With a blank service key it answers 401 to every call: an empty key is never matched
 * by an empty or a missing header.
 */
internal fun Route.accountEraseRoute(store: JobStore, serviceKey: String) {
    val key = serviceKey.toByteArray(Charsets.UTF_8)
    post("/internal/v1/account-erase") {
        // A missing header is compared too, against zero bytes of the key's length.
        val presented = call.request.headers["X-Service-Key"]?.toByteArray(Charsets.UTF_8) ?: ByteArray(key.size)
        if (serviceKey.isBlank() || !MessageDigest.isEqual(presented, key)) {
            answer(call, HttpStatusCode.Unauthorized, "error", "unauthorized")
            return@post
        }
        val body = try {
            call.receiveChannel().readBuffer(MAX_ERASE_BODY_BYTES + 1).readByteArray()
        } catch (unread: java.io.IOException) {
            answer(call, HttpStatusCode.BadRequest, "error", "bad_request")
            return@post
        }
        if (body.size > MAX_ERASE_BODY_BYTES) {
            answer(call, HttpStatusCode.PayloadTooLarge, "error", "payload_too_large")
            return@post
        }
        val order = parseOrder(body.decodeToString())
        if (order == null) {
            answer(call, HttpStatusCode.BadRequest, "error", "bad_request")
            return@post
        }
        val erased = try {
            // A final erase counts only with an empty log: sync-api asks again after a 503, never after a 200.
            store.eraseAccount(order.accountId, order.forGood) || !order.forGood
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            false
        }
        if (erased) {
            answer(call, HttpStatusCode.OK, "status", "erased")
        } else {
            answer(call, HttpStatusCode.ServiceUnavailable, "error", "unavailable")
        }
    }
}

// Both texts are fixed words of this file, so no escaping is needed.
private suspend fun answer(call: ApplicationCall, status: HttpStatusCode, name: String, word: String) {
    call.respondText("{\"$name\":\"$word\"}", ContentType.Application.Json, status)
}
