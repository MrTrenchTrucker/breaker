package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.tokens.ResolvedToken
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

/**
 * Installs `POST /v1/admin/test-service` on this application.
 *
 * Asks whisper-server whether the forwarder it really uses answers its health check, sent with the key
 * whisper-server holds. The only address is the configured [whisperHealthUrl]; the request body and the
 * admin supply none.
 *
 * Order: bearer header, token resolve (throw -> 503), no live token 401, non-admin 403. Then:
 * - blank or non-health [whisperHealthUrl]: 200 {"reachable":false} and the probe is NOT called.
 * - REACHABLE: 200 {"reachable":true}
 * - KEY_REFUSED: 200 {"reachable":false,"state":"key_refused"}
 * - SWITCHED_OFF: 200 {"reachable":false,"state":"switched_off"}
 * - SETTING_UNKNOWN: 200 {"reachable":false,"state":"setting_unknown"}
 * - NOT_REACHABLE: 200 {"reachable":false}
 * - any exception except CancellationException -> 200 {"reachable":false} (no exception text)
 * - CancellationException -> rethrown.
 *
 * No request body is read. NO logging anywhere.
 */
internal fun Application.adminTestServiceRoute(
    tokenStore: TokenStore,
    whisperHealthUrl: String,
    probe: suspend (String) -> ForwarderState = { probeForwarder(it) },
) {
    routing {
        post("/v1/admin/test-service") {
            val presented = bearerToken(call.request.header("Authorization"))
            val resolved: ResolvedToken? = try {
                tokenStore.resolve(presented)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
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

            val target: String? = forwarderHealthUrl(whisperHealthUrl)
            val state: ForwarderState = if (target == null) {
                ForwarderState.NOT_REACHABLE
            } else {
                try {
                    probe(target)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    ForwarderState.NOT_REACHABLE
                }
            }
            call.respondText(testServiceBody(state), ContentType.Application.Json, HttpStatusCode.OK)
        }
    }
}

/** The answer body. `reachable` is true only for REACHABLE; every other state but NOT_REACHABLE names itself. */
internal fun testServiceBody(state: ForwarderState): String = when (state) {
    ForwarderState.REACHABLE -> """{"reachable":true}"""
    ForwarderState.KEY_REFUSED -> """{"reachable":false,"state":"key_refused"}"""
    ForwarderState.SWITCHED_OFF -> """{"reachable":false,"state":"switched_off"}"""
    ForwarderState.SETTING_UNKNOWN -> """{"reachable":false,"state":"setting_unknown"}"""
    ForwarderState.NOT_REACHABLE -> """{"reachable":false}"""
}
