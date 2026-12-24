package dev.breaker.server.training.http

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.readRemaining
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray

/** What the erase route needs: the shared service key, and the erase; false means "not all gone yet". */
internal class AccountEraser(val serviceKey: String, val erase: suspend (accountId: Long, gone: Boolean) -> Boolean)

/** No key and nothing to erase: every call is 401. */
internal val NoAccountEraser = AccountEraser("") { _, _ -> false }

private const val MAX_BODY_BYTES = 4096

private const val WS = "[ \\t\\r\\n]*"
private const val ID = "\"account_id\"$WS:$WS([1-9][0-9]{0,18})"
private const val GONE = "\"gone\"$WS:$WS(true|false)"
private val ID_FIRST = Regex("$WS\\{$WS$ID$WS,$WS$GONE$WS\\}$WS")
private val GONE_FIRST = Regex("$WS\\{$WS$GONE$WS,$WS$ID$WS\\}$WS")

/** Exactly the two members, in either order; null for anything else and for an id below 1. */
private fun parseErase(body: String): Pair<Long, Boolean>? {
    val (id, gone) = ID_FIRST.matchEntire(body)?.destructured?.let { (id, gone) -> id to gone }
        ?: GONE_FIRST.matchEntire(body)?.destructured?.let { (gone, id) -> id to gone }
        ?: return null
    return id.toLongOrNull()?.let { it to (gone == "true") }
}

/**
 * The service key in constant time; a missing header runs the same compare against a filler. With no
 * configured key (empty or blank) nothing matches, so empty never equals empty.
 */
private fun sameKey(presented: String?, configured: String): Boolean {
    if (configured.isBlank()) return false
    val key = configured.toByteArray(Charsets.UTF_8)
    val same = MessageDigest.isEqual(presented?.toByteArray(Charsets.UTF_8) ?: ByteArray(key.size), key)
    return presented != null && same
}

/** `POST /internal/v1/account-erase`, called by sync-api only; the proxy answers 404 under /internal/. */
internal fun Route.accountEraseRoute(eraser: AccountEraser) {
    post("/internal/v1/account-erase") {
        if (!sameKey(call.request.headers["X-Service-Key"], eraser.serviceKey)) {
            return@post call.answer(HttpStatusCode.Unauthorized, """{"error":"unauthorized"}""")
        }
        val declared = call.request.headers["Content-Length"]?.toLongOrNull()
        if (declared != null && declared > MAX_BODY_BYTES) return@post call.tooLarge()
        val body = try {
            call.receiveChannel().readRemaining(MAX_BODY_BYTES + 1L).readByteArray()
        } catch (_: IOException) {
            return@post call.badRequest()
        }
        if (body.size > MAX_BODY_BYTES) return@post call.tooLarge()
        val (accountId, gone) = parseErase(String(body, Charsets.UTF_8)) ?: return@post call.badRequest()
        val erased = try {
            eraser.erase(accountId, gone)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }
        if (erased) {
            call.answer(HttpStatusCode.OK, """{"status":"erased"}""")
        } else {
            call.answer(HttpStatusCode.ServiceUnavailable, """{"error":"unavailable"}""")
        }
    }
}

private suspend fun ApplicationCall.tooLarge() = answer(HttpStatusCode.PayloadTooLarge, """{"error":"payload_too_large"}""")

private suspend fun ApplicationCall.badRequest() = answer(HttpStatusCode.BadRequest, """{"error":"bad_request"}""")

private suspend fun ApplicationCall.answer(status: HttpStatusCode, body: String) {
    respondText(body, ContentType.Application.Json, status)
}
