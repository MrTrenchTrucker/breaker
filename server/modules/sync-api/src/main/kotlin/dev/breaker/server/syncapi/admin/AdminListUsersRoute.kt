package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.escapeJsonString
import dev.breaker.server.syncapi.tokens.ResolvedToken
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

/** The most accounts one answer carries; a larger table sets truncated and returns this many. */
internal const val ADMIN_USER_LIST_LIMIT = 500

/**
 * Installs `GET /v1/admin/users` on this application.
 *
 * Admin-only: answers the first [ADMIN_USER_LIST_LIMIT] accounts ordered by username_lower,
 * each as username and role, plus a truncated flag that is true when the
 * table holds more than that many. It selects only those two columns, so no verifier
 * hash, salt, wrapped key material or token reaches the body.
 *
 * Order: bearer token (401 when missing or dead), admin role (403), then the store. A store
 * failure answers the unchanging 503 and the exception text never reaches a body, a log or a
 * message. A cancellation is rethrown (it is a shutdown, not a store error).
 *
 * Hand-written JSON - no serialization library, no api-contracts import.
 */
internal fun Application.adminListUsersRoute(tokenStore: TokenStore, accountStore: AccountStore) {
    routing {
        get("/v1/admin/users") {
            val token = bearerToken(call.request.header("Authorization"))
            val resolved: ResolvedToken? = try {
                tokenStore.resolve(token)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@get
            }
            if (resolved == null) {
                call.respondText(UNAUTHORIZED_BODY, ContentType.Application.Json, HttpStatusCode.Unauthorized)
                return@get
            }
            if (!isAdmin(resolved)) {
                call.respondText(FORBIDDEN_BODY, ContentType.Application.Json, HttpStatusCode.Forbidden)
                return@get
            }
            val listing = try {
                accountStore.listAccounts(ADMIN_USER_LIST_LIMIT)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@get
            }
            val users = listing.users.joinToString(
                separator = ",",
                prefix = "[",
                postfix = "]",
            ) { user ->
                """{"username":${escapeJsonString(user.username)},"role":${escapeJsonString(user.role.dbValue)}}"""
            }
            val body = """{"users":$users,"truncated":${if (listing.truncated) "true" else "false"}}"""
            call.respondText(body, ContentType.Application.Json, HttpStatusCode.OK)
        }
    }
}
