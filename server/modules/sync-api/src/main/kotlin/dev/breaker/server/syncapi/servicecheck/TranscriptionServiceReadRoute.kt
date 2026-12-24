package dev.breaker.server.syncapi.servicecheck

import dev.breaker.server.syncapi.escapeJsonString
import dev.breaker.server.syncapi.settings.StoredTranscriptionService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.CancellationException

/**
 * `GET /internal/v1/transcription-service`: the saved transcription service for whisper-server, with its API key.
 * This is the only answer of sync-api that holds that key, so the route is mounted on the internal listener only,
 * and the service key is checked before [read] is called.
 */
internal fun Route.transcriptionServiceReadRoute(
    serviceKey: String,
    read: suspend () -> StoredTranscriptionService?,
) {
    val key = ServiceKey(serviceKey)

    get("/internal/v1/transcription-service") {
        if (!key.matches(call.request.headers["X-Service-Key"])) {
            refuse(call, HttpStatusCode.Forbidden, "bad_service_key")
            return@get
        }
        answerSavedService(call, read)
    }
}

/**
 * Answers what [read] gives. A failed read is 503 and never "nothing saved": whisper-server uses the address of
 * its environment only after an answer that nothing is saved, and audio must not go to a service the admin has
 * replaced. A cancellation is passed on. The text of a failure reaches no body.
 */
internal suspend fun answerSavedService(call: ApplicationCall, read: suspend () -> StoredTranscriptionService?) {
    val stored: StoredTranscriptionService? = try {
        read()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        refuse(call, HttpStatusCode.ServiceUnavailable, "unavailable")
        return
    }
    call.respondText(savedServiceBody(stored), ContentType.Application.Json, HttpStatusCode.OK)
}

/** The 200 body. A row that is not in use reads as nothing saved, without its address and its key. */
private fun savedServiceBody(stored: StoredTranscriptionService?): String {
    if (stored == null || !stored.inUse) return """{"saved":false}"""
    val apiKey = stored.apiKey?.let { escapeJsonString(it) } ?: "null"
    return """{"saved":true,"base_url":${escapeJsonString(stored.baseUrl)},"enabled":${stored.enabled},"api_key":$apiKey}"""
}
