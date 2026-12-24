package dev.breaker.server.syncapi.status

import dev.breaker.server.syncapi.admin.ForwarderState
import dev.breaker.server.syncapi.admin.SERVICE_UNAVAILABLE_BODY
import dev.breaker.server.syncapi.admin.UNAUTHORIZED_BODY
import dev.breaker.server.syncapi.admin.bearerToken
import dev.breaker.server.syncapi.tokens.ResolvedToken
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.CancellationException

/**
 * `GET /v1/status`: which services are up, for any signed-in user (a session or an agent token; no
 * role check and no scope check). Names and booleans, and for a speech service that is down one word
 * of a closed list; no address, no key and no other text. sync-api is up because it answered.
 * [whisper] is null when no whisper-server health URL is configured: then whisper-server is not
 * listed at all, so a stack without it never shows "down". A failing probe is "up": false, never a 500.
 * [speech] is the speech service whisper-server sends audio to. It is asked and listed only while
 * whisper-server is up: otherwise nobody knows its state, and the whisper-server entry is down. In every
 * other case it is listed, also when it does not answer in time: the app reads a list without a down entry
 * as "all services are up".
 */
internal fun Route.statusRoute(tokenStore: TokenStore, whisper: StatusProbe?, speech: ForwarderStatus? = null) {
    get("/v1/status") {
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
        val whisperUp = whisper?.isUp()
        val speechState = if (whisperUp == true) speech?.state() else null
        call.respondText(statusBody(whisperUp, speechState), ContentType.Application.Json, HttpStatusCode.OK)
    }
}

/**
 * The answer body: sync-api always, whisper-server only when it is configured ([whisperUp] not null), and last
 * the speech service when its state is known ([speech] not null). `reason` is there only when it is down.
 */
internal fun statusBody(whisperUp: Boolean?, speech: ForwarderState? = null): String {
    val whisper = if (whisperUp == null) "" else ",{\"name\":\"whisper-server\",\"up\":$whisperUp}"
    val speechService = when (speech) {
        null -> ""
        ForwarderState.REACHABLE -> ",{\"name\":\"speech-service\",\"up\":true}"
        else -> ",{\"name\":\"speech-service\",\"up\":false,\"reason\":\"${speech.wire}\"}"
    }
    return """{"services":[{"name":"sync-api","up":true}$whisper$speechService]}"""
}
