package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.settings.StoredTranscriptionService
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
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
 * Probes the stored transcription service base URL and answers whether it is reachable.
 * The probe is only called when the stored row exists, is enabled, and its base_url
 * passes the base URL validator.
 *
 * Order: bearer header, token resolve (throw -> 503), no live token 401,
 * non-admin 403, store.read() (throw -> 503). Then:
 * - no stored row, or enabled false, or base_url refused by validator: 200 {"reachable":false}
 *   and the probe is NOT called.
 * - otherwise call probe(baseUrl) with the exact stored string:
 *   true -> 200 {"reachable":true}
 *   false -> 200 {"reachable":false}
 *   any exception except CancellationException -> 200 {"reachable":false} (no exception text)
 *   CancellationException -> rethrown.
 *
 * No request body is read. NO logging anywhere.
 */
internal fun Application.adminTestServiceRoute(
    tokenStore: TokenStore,
    store: TranscriptionServiceStore,
    probe: suspend (String) -> Boolean = { probeServiceBaseUrl(it) }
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
            val stored: StoredTranscriptionService? = try {
                store.read()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@post
            }

            // No stored row, disabled, or validator refuses base_url -> false without calling probe
            if (stored == null || !stored.enabled || !isAcceptableServiceBaseUrl(stored.baseUrl)) {
                call.respondText("""{"reachable":false}""", ContentType.Application.Json, HttpStatusCode.OK)
                return@post
            }

            val reachable: Boolean = try {
                probe(stored.baseUrl)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                false
            }

            call.respondText("""{"reachable":$reachable}""", ContentType.Application.Json, HttpStatusCode.OK)
        }
    }
}
