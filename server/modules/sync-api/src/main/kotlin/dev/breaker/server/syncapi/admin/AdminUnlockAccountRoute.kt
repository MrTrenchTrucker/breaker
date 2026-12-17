package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.UsernameRules
import dev.breaker.server.syncapi.auth.parseObjectFields
import dev.breaker.server.syncapi.auth.receiveAuthBody
import dev.breaker.server.syncapi.auth.respondBadRequest
import dev.breaker.server.syncapi.logAdminUnlock
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.respondUnavailable
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

// The exact 404 body from openapi.yaml for an account that does not exist.
private const val ACCOUNT_NOT_FOUND_BODY =
    """{"error":"not_found","message":"Account not found"}"""

/**
 * Installs `POST /v1/admin/unlock-account` on this application.
 *
 * An admin (a session, or an agent token with the admin scope) clears the wrong-password counts of one
 * account name: the name count and every count held against an address. The route checks, in this
 * order: the caller (401 for any dead, missing or malformed token), the admin role (403), the body size
 * cap (413), the body shape (exactly one member `username`, a string: 400), the name rules and the
 * account (404 for both), then the clear itself, which answers 204 with no body. A store failure answers
 * the fixed 503. It touches no token, password, key or session. Each unlock is logged, with the admin's
 * name and the account name, only after the clear has succeeded.
 */
internal fun Application.adminUnlockAccountRoute(tokenStore: TokenStore, accountStore: AccountStore) {
    routing {
        post("/v1/admin/unlock-account") {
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
            val username = parseObjectFields(body, required = listOf("username"))?.get("username")
            if (username == null) {
                call.respondBadRequest()
                return@post
            }
            if (!UsernameRules.isValid(username)) {
                call.respondText(ACCOUNT_NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                return@post
            }

            val known = try {
                accountStore.accountIdOfFolded(UsernameRules.fold(username))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondUnavailable()
                return@post
            }
            if (known == null) {
                call.respondText(ACCOUNT_NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                return@post
            }

            try {
                accountStore.clearAttempts(username)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondUnavailable()
                return@post
            }
            val adminName = try {
                tokenStore.usernameOf(resolved.accountId) ?: "unknown"
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                "unknown"
            }
            logAdminUnlock(adminName, UsernameRules.fold(username))
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
