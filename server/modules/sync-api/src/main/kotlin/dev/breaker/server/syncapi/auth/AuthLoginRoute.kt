package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.AuthVerifier
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.VerifyResult
import dev.breaker.server.syncapi.tokens.IssueResult
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.respondUnavailable
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import java.util.Base64

/**
 * Installs `POST /v1/auth/login` on this application.
 *
 * The route verifies the presented credentials and, on success, issues a session
 * token. The response carries the account's role and key material (null together
 * for a keyless account).
 *
 * Hand-written JSON — no serialization library, no api-contracts import.
 * Wire names match openapi.yaml exactly.
 */
/** Rate-limit caps (constants, source: ADR-041 Update "login"). */
internal const val LOGIN_PER_ADDRESS: Int = 20
internal const val LOGIN_GLOBAL: Int = 240

internal fun Application.authLoginRoute(
    accountStore: AccountStore,
    tokenStore: TokenStore,
    // Null means no limit and is for tests only: the module always passes the shared store, and a source-text
    // test pins that call.
    counterStore: RateLimitCounterStore? = null,
) {
    routing {
        post("/v1/auth/login") {
            // The address limit runs first: before the body is read and before any hash or lookup, so a known name,
            // an unknown name and a malformed body are counted the same (ADR-041 Update "login").
            if (counterStore != null) {
                val refused = checkRateLimits(
                    call,
                    counterStore,
                    accountStore.settings,
                    "login",
                    LOGIN_PER_ADDRESS,
                    LOGIN_GLOBAL,
                    byNetwork = true,
                )
                if (refused != null) {
                    respondLimitBlock(call, refused)
                    return@post
                }
            }
            val body = call.receiveAuthBody() ?: return@post
            val request = parseLoginRequest(body)
            if (request == null) {
                call.respondText(
                    """{"error":"bad_request","message":"Invalid request body"}""",
                    ContentType.Application.Json,
                    HttpStatusCode.BadRequest,
                )
                return@post
            }
            // The name is checked as sent, before any check of the credentials, by the one rule the rename uses.
            // A refused name answers the one bad-request body, as the complete reset and the hand-off do for the
            // same refusal. The session stores the trimmed name.
            val sentName = request.deviceName
            if (sentName != null && !isValidDeviceName(sentName)) {
                call.respondBadRequest()
                return@post
            }
            val sessionName = sentName?.trim()

            val verifierBytes = try {
                Base64.getDecoder().decode(request.authVerifier)
            } catch (e: IllegalArgumentException) {
                null
            }
            val verifier = verifierBytes?.let { AuthVerifier.fromBytes(it) }
            if (verifier == null) {
                // Verifier is not valid base64 or not 32 bytes — bad credentials.
                call.respondText(
                    """{"error":"unauthorized","message":"Invalid username or verifier"}""",
                    ContentType.Application.Json,
                    HttpStatusCode.Unauthorized,
                )
                return@post
            }

            // A store failure in verify, keysFor or issueSession answers the fixed 503, never a 500.
            val result = try {
                accountStore.verify(request.username, verifier, signinAddressKey(call, counterStore))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                call.respondUnavailable()
                return@post
            }
            when (result) {
                is VerifyResult.Verified -> {
                    val keys = try {
                        accountStore.keysFor(result.accountId)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        call.respondUnavailable()
                        return@post
                    }
                    if (keys == null) {
                        call.respondText(
                            """{"error":"unauthorized","message":"Invalid username or verifier"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized,
                        )
                        return@post
                    }
                    val issued = try {
                        tokenStore.issueSession(result.accountId, sessionName)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        call.respondUnavailable()
                        return@post
                    }
                    // Any result but Issued, ResetPending included (a reset landed between the verify and the
                    // insert), gets the fixed 401 of a wrong verifier. No wrong try is counted for it.
                    when (issued) {
                        is IssueResult.Issued -> {
                            call.respondText(
                                buildLoginResponse(result.accountId, result.role.dbValue, issued.token.secret.reveal(), keys),
                                ContentType.Application.Json,
                                HttpStatusCode.OK,
                            )
                        }
                        else -> {
                            call.respondText(
                                """{"error":"unauthorized","message":"Invalid username or verifier"}""",
                                ContentType.Application.Json,
                                HttpStatusCode.Unauthorized,
                            )
                        }
                    }
                }
                VerifyResult.Rejected -> {
                    call.respondText(
                        """{"error":"unauthorized","message":"Invalid username or verifier"}""",
                        ContentType.Application.Json,
                        HttpStatusCode.Unauthorized,
                    )
                }
                is VerifyResult.Locked -> {
                    call.respondLocked()
                }
            }
        }
    }
}

/**
 * Answers 423 for a locked name with the fixed sentence, disclosing nothing about how long. Login and
 * change-password both answer a locked name with it.
 */
internal suspend fun ApplicationCall.respondLocked() {
    respondText(
        """{"error":"locked","message":"Too many wrong tries. Try again later."}""",
        ContentType.Application.Json,
        HttpStatusCode.Locked,
    )
}

internal data class LoginRequest(
    val username: String,
    val authVerifier: String,
    // The optional device name as sent, before the route checks it; null means no name.
    val deviceName: String? = null,
) {
    override fun toString(): String =
        "LoginRequest(username=$username, authVerifier=<redacted>)"
}

/**
 * Parses a login request body.
 *
 * Returns null unless the body is a valid JSON object whose fields are "username" and
 * "auth_verifier", both strings, and optionally "device_name": a string, or null for no name.
 * Rejects malformed JSON, missing fields, wrong types, and extra unknown fields. The route
 * checks the device name.
 */
private fun parseLoginRequest(body: String): LoginRequest? {
    val trimmed = body.trim()
    if (trimmed.length < 2 || trimmed[0] != '{' || trimmed[trimmed.length - 1] != '}') {
        return null
    }

    val inner = trimmed.substring(1, trimmed.length - 1).trim()
    if (inner.isEmpty()) return null

    var pos = 0
    var username: String? = null
    var authVerifier: String? = null
    var fieldCount = 0
    var deviceNameSeen = false
    var deviceName: String? = null

    while (pos < inner.length) {
        // Skip whitespace and commas between fields
        while (pos < inner.length && (inner[pos].isWhitespace() || inner[pos] == ',')) pos++
        if (pos >= inner.length) break

        // Key must be a JSON string
        if (inner[pos] != '"') return null
        val keyResult = parseJsonString(inner, pos) ?: return null
        val (key, keyEnd) = keyResult
        pos = keyEnd

        // Skip whitespace before colon
        while (pos < inner.length && inner[pos].isWhitespace()) pos++

        // Colon separates key from value
        if (pos >= inner.length || inner[pos] != ':') return null
        pos++

        // Skip whitespace after colon
        while (pos < inner.length && inner[pos].isWhitespace()) pos++

        fieldCount++
        if (key == "device_name") {
            // The optional name: a JSON string, or the literal null for no name. Any other value is refused.
            if (deviceNameSeen) return null
            deviceNameSeen = true
            if (inner.startsWith("null", pos)) {
                pos += 4
            } else {
                if (pos >= inner.length || inner[pos] != '"') return null
                val nameResult = parseJsonString(inner, pos) ?: return null
                deviceName = nameResult.first
                pos = nameResult.second
            }
            continue
        }

        // Value must be a JSON string (rejects numbers, booleans, null, objects, arrays)
        if (pos >= inner.length || inner[pos] != '"') return null
        val valueResult = parseJsonString(inner, pos) ?: return null
        val (value, valueEnd) = valueResult
        pos = valueEnd

        when (key) {
            "username" -> username = value
            "auth_verifier" -> authVerifier = value
            else -> return null  // Extra unknown field — reject
        }
    }

    // The device name is one of the fields only when it is present; a duplicate or a missing member is refused.
    if (fieldCount != (if (deviceNameSeen) 3 else 2)) return null
    return LoginRequest(username ?: return null, authVerifier ?: return null, deviceName)
}

/**
 * Parses a JSON string starting at [start] (which must point to `"`).
 * Returns the decoded string and the position after the closing quote,
 * or null if the string is malformed.
 */
private fun parseJsonString(text: String, start: Int): Pair<String, Int>? {
    if (start >= text.length || text[start] != '"') return null
    val sb = StringBuilder()
    var pos = start + 1
    while (pos < text.length) {
        val ch = text[pos]
        when {
            ch == '"' -> return Pair(sb.toString(), pos + 1)
            ch == '\\' -> {
                pos++
                if (pos >= text.length) return null
                when (text[pos]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (pos + 4 >= text.length) return null
                        val hex = text.substring(pos + 1, pos + 5)
                        if (!isFourHexDigits(hex)) return null
                        sb.append(hex.toInt(16).toChar())
                        pos += 4
                    }
                    else -> return null
                }
                pos++
            }
            else -> {
                sb.append(ch)
                pos++
            }
        }
    }
    return null
}
