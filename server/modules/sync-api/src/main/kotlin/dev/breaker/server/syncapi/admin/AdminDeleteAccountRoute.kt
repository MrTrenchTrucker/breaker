package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accountdelete.AccountDeleter
import dev.breaker.server.syncapi.accountdelete.DeleteOutcome
import dev.breaker.server.syncapi.auth.parseObjectFields
import dev.breaker.server.syncapi.auth.receiveAuthBody
import dev.breaker.server.syncapi.auth.respondBadRequest
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.respondUnavailable
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

/**
 * Installs `POST /v1/admin/delete-account` on this application.
 *
 * An admin (a session, or an agent token with the admin scope) deletes one account and everything it
 * holds on the server. The body names the account twice (`username` and `confirm`, equal character by
 * character), so that a delete is never the result of one wrong value. The route checks the caller, the
 * admin role and the body; [AccountDeleter] does the rest.
 */
internal fun Application.adminDeleteAccountRoute(tokenStore: TokenStore, deleter: AccountDeleter) {
    routing {
        post("/v1/admin/delete-account") {
            val presented = bearerToken(call.request.header("Authorization"))
            val resolved = try {
                tokenStore.resolve(presented)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondUnavailable()
                return@post
            }
            if (resolved == null) {
                call.respondText(UNAUTHORIZED_BODY, ContentType.Application.Json, HttpStatusCode.Unauthorized)
                return@post
            }
            if (!isAdmin(resolved)) {
                call.respondText(FORBIDDEN_BODY, ContentType.Application.Json, HttpStatusCode.Forbidden)
                return@post
            }

            val body = call.receiveAuthBody() ?: return@post
            val members = parseObjectFields(body, required = listOf("username", "confirm"))
            val username = members?.get("username")
            if (username == null || members?.get("confirm") != username) {
                call.respondBadRequest()
                return@post
            }
            call.respondOutcome(deleter.delete(resolved.accountId, username))
        }
    }
}

private suspend fun ApplicationCall.respondOutcome(outcome: DeleteOutcome) {
    val (status, body) = when (outcome) {
        DeleteOutcome.NotAdmin -> HttpStatusCode.Forbidden to FORBIDDEN_BODY
        DeleteOutcome.NotFound ->
            HttpStatusCode.NotFound to """{"error":"not_found","message":"Account not found"}"""
        DeleteOutcome.OwnAccount ->
            HttpStatusCode.Conflict to """{"error":"own_account","message":"You can not delete your own account."}"""
        DeleteOutcome.IsAdmin ->
            HttpStatusCode.Conflict to """{"error":"is_admin","message":"Take away the admin role first."}"""
        DeleteOutcome.TrainingOff -> HttpStatusCode.Conflict to
            """{"error":"training_off","message":"Training is switched off, so recordings can not be removed. Switch it on, then delete."}"""
        DeleteOutcome.SpeechQueueUnavailable -> HttpStatusCode.ServiceUnavailable to
            """{"error":"speech_queue_unavailable","message":"The speech queue did not answer, so the account is still there, but signed out. Try again."}"""
        DeleteOutcome.TrainingUnavailable -> HttpStatusCode.ServiceUnavailable to
            """{"error":"training_unavailable","message":"The training server did not answer, so the account is still there, but signed out. Try again."}"""
        DeleteOutcome.ServerPartsUnavailable -> HttpStatusCode.ServiceUnavailable to
            """{"error":"server_parts_unavailable","message":"The speech queue and the training server did not answer, so the account is still there, but signed out. Try again."}"""
        DeleteOutcome.Unavailable -> HttpStatusCode.ServiceUnavailable to SERVICE_UNAVAILABLE_BODY
        DeleteOutcome.Finishing -> HttpStatusCode.Accepted to """{"status":"finishing"}"""
        DeleteOutcome.Deleted -> HttpStatusCode.OK to """{"status":"deleted"}"""
    }
    respondText(body, ContentType.Application.Json, status)
}
