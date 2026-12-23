package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.tokens.DeviceSession
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.formatInstantMs
import dev.breaker.server.syncapi.transcriptions.sessionOrRefuse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing

/**
 * Installs `GET /v1/auth/devices`, `PUT /v1/auth/devices/{id}`, `DELETE /v1/auth/devices/{id}` and
 * `POST /v1/auth/devices/sign-out-all` on this application.
 *
 * The GET lists the caller's live sessions, oldest first, at most 50 rows. Each row holds the
 * token id, the stored device name or null, the last-seen text, the creation text and whether the row is the token
 * that was presented. PUT renames one device of the caller and answers 204 when it was live,
 * 400 with the fixed bad-request body when the body or name is malformed, and 404 with the
 * fixed not-found body otherwise. DELETE revokes one device of the caller and answers 204 when
 * it was live and 404 with the fixed not-found body otherwise. POST revokes every live session
 * of the caller (keeping a keep id that matches no live session) and answers 204. A missing or
 * dead token answers 401, an agent token answers 403 and a store failure answers 503, each with
 * the module's fixed body; nothing else is written and no part of an id is echoed into a body.
 *
 * Hand-written JSON for responses: no serialization library, no api-contracts import.
 * A private escaper writes the name so a quote, a backslash, a newline or an emoji
 * cannot break the body. Request parsing reuses the strict parser from AuthHandoffRoutes.
 */
internal fun Application.authDevicesRoute(tokenStore: TokenStore) {
    routing {
        get("/v1/auth/devices") {
            val resolved = call.sessionOrRefuse(tokenStore) ?: return@get
            val sessions = when (val guarded = call.guardedStoreCall {
                tokenStore.deviceSessions(resolved.accountId)
            }) {
                is StoreCall.Done -> guarded.value
                StoreCall.Failed -> return@get
            }
            val body = renderDeviceList(sessions, resolved.tokenId)
            call.respondText(body, ContentType.Application.Json, HttpStatusCode.OK)
        }

        delete("/v1/auth/devices/{id}") {
            val resolved = call.sessionOrRefuse(tokenStore) ?: return@delete
            val deviceId = call.parameters["id"]?.let(::parseDeviceId)
            if (deviceId == null) {
                call.respondText(NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                return@delete
            }
            when (val guarded = call.guardedStoreCall {
                tokenStore.revokeDeviceOf(resolved.accountId, deviceId)
            }) {
                is StoreCall.Done -> {
                    if (guarded.value) {
                        call.respond(HttpStatusCode.NoContent)
                    } else {
                        call.respondText(NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                    }
                }
                StoreCall.Failed -> return@delete
            }
        }

        put("/v1/auth/devices/{id}") {
            val resolved = call.sessionOrRefuse(tokenStore) ?: return@put
            val deviceId = call.parameters["id"]?.let(::parseDeviceId)
            if (deviceId == null) {
                call.respondText(NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                return@put
            }
            val name = parseRenameBody(call) ?: return@put
            when (val guarded = call.guardedStoreCall {
                tokenStore.renameDevice(resolved.accountId, deviceId, name)
            }) {
                is StoreCall.Done -> {
                    if (guarded.value) {
                        call.respond(HttpStatusCode.NoContent)
                    } else {
                        call.respondText(NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                    }
                }
                StoreCall.Failed -> return@put
            }
        }

        post("/v1/auth/devices/sign-out-all") {
            val resolved = call.sessionOrRefuse(tokenStore) ?: return@post
            when (call.guardedStoreCall { tokenStore.revokeOtherSessions(resolved.accountId, NO_SESSION_KEPT) }) {
                is StoreCall.Done -> call.respond(HttpStatusCode.NoContent)
                StoreCall.Failed -> return@post
            }
        }
    }
}

// A keep id that cannot be a live session. revokeOtherSessionsOn's own comment says an id that is not
// one of the account's live sessions (an agent token, another account's session, an already revoked or
// unknown id) spares nothing: every live session is revoked. See TokenStore.kt:168-170.
internal const val NO_SESSION_KEPT = -1L

// The one 404 body: a bad id, an unknown id, another account's id, an agent token id, an already revoked
// or expired id and an id past the 180-day cap all answer this same text. No part of the id is echoed.
internal const val NOT_FOUND_BODY = "{\"error\":\"not_found\",\"message\":\"No such device\"}"

// The one 400 body of a refused rename: a name that is blank, more than 64 code points before trimming, holds an ISO
// control character or an unpaired surrogate, or a body that is not one JSON object with exactly one string member
// "name". A refused device name at sign-in does not answer this body: it answers the generic bad-request body of the
// sign-in route, written by respondBadRequest() in AuthHandoffRoutes.kt. No part of the input is echoed.
internal const val BAD_NAME_BODY = "{\"error\":\"bad_request\",\"message\":\"Device name must be 1-64 characters, not blank, no control characters\"}"

// A device id is decimal digits only: no sign, no leading plus, no spaces, no overflow past Long.
internal fun parseDeviceId(raw: String): Long? {
    if (raw.isEmpty()) return null
    if (raw.any { character -> character < '0' || character > '9' }) return null
    return raw.toLongOrNull()
}

// Reads and validates the rename request body. Returns the validated name (trimmed) on success,
// sends a 413 (too large) or a 400 (any format or validation error) and returns null otherwise.
private suspend fun parseRenameBody(call: ApplicationCall): String? {
    // The shared bounded reader of the auth routes: 413 over the cap, before any parsing.
    val bodyText = call.receiveAuthBody() ?: return null

    // Reuse the strict JSON object parser from AuthHandoffRoutes.
    val fields = parseObjectFields(bodyText, required = listOf("name"), optional = emptyList())
    if (fields == null) {
        call.respondText(BAD_NAME_BODY, ContentType.Application.Json, HttpStatusCode.BadRequest)
        return null
    }

    // The name is checked as sent, by the one rule; the stored name is the trimmed one.
    val sent = fields["name"] ?: ""
    if (!isValidDeviceName(sent)) {
        call.respondText(BAD_NAME_BODY, ContentType.Application.Json, HttpStatusCode.BadRequest)
        return null
    }
    return sent.trim()
}

private fun renderDeviceList(sessions: List<DeviceSession>, currentTokenId: Long): String {
    val out = StringBuilder()
    out.append("{\"devices\":[")
    for (i in sessions.indices.reversed()) {
        if (i < sessions.size - 1) out.append(",")
        val row = sessions[i]
        out.append("{\"id\":")
        out.append(row.id)
        out.append(",\"name\":")
        if (row.name == null) {
            out.append("null")
        } else {
            writeJsonString(out, row.name)
        }
        out.append(",\"last_seen\":")
        writeJsonString(out, formatInstantMs(row.lastSeenMs))
        out.append(",\"created_at\":")
        writeJsonString(out, formatInstantMs(row.createdAtMs))
        out.append(",\"current\":")
        out.append(row.id == currentTokenId)
        out.append("}")
    }
    out.append("]}")
    return out.toString()
}

private fun writeJsonString(out: StringBuilder, value: String) {
    out.append('"')
    for (ch in value) {
        when (ch.code) {
            0x22 -> out.append("\\\"")
            0x5C -> out.append("\\\\")
            0x08 -> out.append("\\b")
            0x0C -> out.append("\\f")
            0x0A -> out.append("\\n")
            0x0D -> out.append("\\r")
            0x09 -> out.append("\\t")
            in 0x00..0x1F -> {
                out.append("\\u00")
                out.append(HEX_DIGITS[(ch.code ushr 4) and 0xF])
                out.append(HEX_DIGITS[ch.code and 0xF])
            }
            else -> out.append(ch)
        }
    }
    out.append('"')
}

private const val HEX_DIGITS = "0123456789abcdef"
