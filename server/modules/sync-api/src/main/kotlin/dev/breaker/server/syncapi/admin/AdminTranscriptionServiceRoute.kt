package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.auth.receiveAuthBody
import dev.breaker.server.syncapi.escapeJsonString
import dev.breaker.server.syncapi.settings.StoredTranscriptionService
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.ResolvedToken
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncJsonLiteral
import dev.breaker.server.syncapi.transcriptions.SyncJsonText
import dev.breaker.server.syncapi.transcriptions.readSyncJsonObject
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

/** The exact 400 error body for /v1/admin/transcription-service PUT. Fixed text; no URL, name or key. */
private const val TRANSCRIPTION_SERVICE_BAD_REQUEST =
    """{"error":"bad_request","message":"transcription service settings are not valid"}"""

/**
 * Installs `GET`, `PUT` and `DELETE /v1/admin/transcription-service`.
 *
 * GET answers the stored row as the object with members name, base_url, api_key_set and
 * enabled; the key text never appears in any answer, only the boolean api_key_set. A row that
 * is not in use has the further member in_use, false. An empty table answers the empty shape
 * with 200. PUT validates the body strictly with readSyncJsonObject, writes through the store,
 * and answers the read-back shape taken from the store, never an echo of the request, so a key
 * the store dropped reads as api_key_set false. DELETE removes the row and its key and answers
 * the empty shape, also when nothing is saved.
 *
 * [onChange] is called after each PUT or DELETE the store has carried out.
 *
 * All methods answer 401 before 403 before any body work. A store or database failure
 * answers 503; a cancellation is rethrown. No logging: no name, URL or key text reaches a
 * body, a log line or an exception message.
 */
internal fun Application.adminTranscriptionServiceRoute(
    tokenStore: TokenStore,
    store: TranscriptionServiceStore,
    onChange: () -> Unit = {},
) {
    routing {
        get("/v1/admin/transcription-service") {
            val presented = bearerToken(call.request.header("Authorization"))
            val resolved: ResolvedToken? = try {
                tokenStore.resolve(presented)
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
            val stored: StoredTranscriptionService? = try {
                store.read()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@get
            }
            call.respondText(transcriptionServiceBody(stored), ContentType.Application.Json, HttpStatusCode.OK)
        }

        put("/v1/admin/transcription-service") {
            val presented = bearerToken(call.request.header("Authorization"))
            val resolved: ResolvedToken? = try {
                tokenStore.resolve(presented)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@put
            }
            if (resolved == null) {
                call.respondText(UNAUTHORIZED_BODY, ContentType.Application.Json, HttpStatusCode.Unauthorized)
                return@put
            }
            if (!isAdmin(resolved)) {
                call.respondText(FORBIDDEN_BODY, ContentType.Application.Json, HttpStatusCode.Forbidden)
                return@put
            }
            val body = call.receiveAuthBody() ?: return@put
            val update = parseTranscriptionServiceBody(body)
            if (update == null) {
                call.respondText(TRANSCRIPTION_SERVICE_BAD_REQUEST, ContentType.Application.Json, HttpStatusCode.BadRequest)
                return@put
            }
            try {
                store.write(update.name, update.baseUrl, update.enabled, update.apiKey)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@put
            }
            onChange()
            val stored: StoredTranscriptionService? = try {
                store.read()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@put
            }
            call.respondText(transcriptionServiceBody(stored), ContentType.Application.Json, HttpStatusCode.OK)
        }

        delete("/v1/admin/transcription-service") {
            val presented = bearerToken(call.request.header("Authorization"))
            val resolved: ResolvedToken? = try {
                tokenStore.resolve(presented)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@delete
            }
            if (resolved == null) {
                call.respondText(UNAUTHORIZED_BODY, ContentType.Application.Json, HttpStatusCode.Unauthorized)
                return@delete
            }
            if (!isAdmin(resolved)) {
                call.respondText(FORBIDDEN_BODY, ContentType.Application.Json, HttpStatusCode.Forbidden)
                return@delete
            }
            try {
                store.clear()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondText(SERVICE_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                return@delete
            }
            onChange()
            call.respondText(transcriptionServiceBody(null), ContentType.Application.Json, HttpStatusCode.OK)
        }
    }
}

/**
 * Builds the answer body from the stored row, or the empty shape when the table holds no row.
 * The key text never appears: only the boolean api_key_set. The member in_use is there only as
 * false, for a row that is not in use. Strings are escaped with
 * escapeJsonString so no name or URL character can break out of its JSON string.
 */
private fun transcriptionServiceBody(stored: StoredTranscriptionService?): String {
    if (stored == null) {
        return """{"name":"","base_url":"","api_key_set":false,"enabled":false}"""
    }
    val inUse = if (stored.inUse) "" else ",\"in_use\":false"
    return """{"name":${escapeJsonString(stored.name)},"base_url":${escapeJsonString(stored.baseUrl)},"api_key_set":${stored.apiKey != null},"enabled":${stored.enabled}$inUse}"""
}

/**
 * Parses a transcription-service PUT body strictly. Returns null on any refusal: not exactly
 * one JSON object (readSyncJsonObject refuses duplicate members, nesting, bad escapes and
 * trailing text), a missing required member, a value of the wrong type, an unknown member
 * name, a name outside 1 to 64 characters or holding a control character or DEL, a base URL
 * the base URL validator refuses, or an api_key outside 1 to 512 characters or with a character
 * outside 0x21 to 0x7E, which no request header can carry. An absent or null api_key keeps the
 * stored key when the server stays the same (the store decides); a string replaces it.
 */
private fun parseTranscriptionServiceBody(body: String): ParsedTranscriptionServiceBody? {
    val members = readSyncJsonObject(body) ?: return null
    var name: String? = null
    var baseUrl: String? = null
    var enabled: Boolean? = null
    var apiKey: String? = null
    for ((key, value) in members) {
        when (key) {
            "name" -> {
                val text = value as? SyncJsonText ?: return null
                val candidate = text.value
                if (candidate.length < 1 || candidate.length > 64) return null
                for (ch in candidate) {
                    if (ch.code < 0x20 || ch.code == 0x7F) return null
                }
                name = candidate
            }
            "base_url" -> {
                val text = value as? SyncJsonText ?: return null
                val candidate = text.value
                if (!isAcceptableServiceBaseUrl(candidate)) return null
                baseUrl = candidate
            }
            "enabled" -> {
                val literal = value as? SyncJsonLiteral ?: return null
                enabled = when (literal.text) {
                    "true" -> true
                    "false" -> false
                    else -> return null
                }
            }
            "api_key" -> {
                when (value) {
                    is SyncJsonText -> {
                        val candidate = value.value
                        if (candidate.length < 1 || candidate.length > 512) return null
                        for (ch in candidate) {
                            if (ch.code < 0x21 || ch.code > 0x7E) return null
                        }
                        apiKey = candidate
                    }
                    is SyncJsonLiteral -> {
                        if (value.text != "null") return null
                        apiKey = null
                    }
                    else -> return null
                }
            }
            else -> return null
        }
    }
    val resolvedName = name ?: return null
    val resolvedBaseUrl = baseUrl ?: return null
    val resolvedEnabled = enabled ?: return null
    return ParsedTranscriptionServiceBody(resolvedName, resolvedBaseUrl, resolvedEnabled, apiKey)
}

/** The parsed PUT body. Not a data class: its toString must never expose the key text. */
private class ParsedTranscriptionServiceBody(
    val name: String,
    val baseUrl: String,
    val enabled: Boolean,
    val apiKey: String?,
)
