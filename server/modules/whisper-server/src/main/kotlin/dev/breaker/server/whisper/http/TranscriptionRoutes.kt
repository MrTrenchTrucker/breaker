package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.jobs.AccountGoneException
import dev.breaker.server.whisper.jobs.JobPoll
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.QueueFullException
import dev.breaker.server.whisper.jobs.SealTargetKey
import dev.breaker.server.whisper.json.escapeJsonString
import dev.breaker.server.whisper.worker.ForwarderHealthState
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

/**
 * The account the fake test token resolves to by default (the test harness lives in the test
 * compilation, which sees this module's internal symbols). Kept in main so the harness can name
 * a concrete owner account; the routes themselves never use a constant - the owner is whatever
 * the presented token resolves to.
 */
internal const val OWNER_ACCOUNT_ID: Long = 1L

/** The single 404 reason for a GET the caller cannot satisfy: an unknown id, a non-numeric id, or a
 *  done job whose result has passed its TTL. One string, so the caller always sees the same reason. */
private const val UNKNOWN_OR_EXPIRED = "unknown or expired"


/** The upload cap, in bytes. Source: the OpenAI audio-transcriptions API limit - this front is deliberately OpenAI-shaped (module card). */
internal const val MAX_AUDIO_BYTES: Long = 25L * 1024 * 1024

internal fun Route.transcriptionRoutes(
    store: JobStore,
    wakeWorker: () -> Unit,
    readMultipart: suspend ApplicationCall.() -> MultiPartData = { receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1) },
    uptime: () -> String = { "0h0m0s" },
    tokenCheck: TokenCheck = FailClosedTokenCheck,
    limit: AgentRateLimit? = null,
    userLimit: UserRateLimit? = null,
    pollLimit: UserRateLimit? = null,
    maxRequestBodyBytes: Long = MAX_REQUEST_BODY_BYTES_DEFAULT,
    forwarderHealth: (suspend () -> ForwarderHealthState)? = null,
    dictationOff: (suspend () -> Boolean)? = null,
) {
    post("/v1/audio/transcriptions") {
        // Auth first, before the upload is read: a refused token costs nothing but the header.
        // The enqueue moves a live session token's expiry (use); a refused token is one plain 401,
        // an unavailable token check is one plain 503 ("unavailable", error-only body).
        val account: AuthOutcome.Live = when (val auth = resolveAccount(call, tokenCheck::use)) {
            is AuthOutcome.Refused -> {
                respondError(call, HttpStatusCode.Unauthorized, "unauthorized")
                return@post
            }
            is AuthOutcome.Unavailable -> {
                respondError(call, HttpStatusCode.ServiceUnavailable, "unavailable")
                return@post
            }
            is AuthOutcome.Live -> auth
        }
        // The admin has switched transcription off: refused before the limits and the upload, so it costs the caller
        // no slot. No Retry-After: nobody knows when it is switched on again, and a caller would keep trying.
        if (dictationOff?.invoke() == true) {
            respondError(call, HttpStatusCode.ServiceUnavailable, "transcription is switched off")
            return@post
        }
        // Per-agent-token limit (T19): only agent tokens are counted; session tokens are
        // never limited and create no counter. It runs BEFORE the per-account check so a
        // request refused by T19 uses no account slot.
        if (account.kind == "agent") {
            limit?.let { lim ->
                val result = lim.allow(account.token)
                if (result is LimitResult.Refused) {
                    call.response.headers.append("Retry-After", result.retryAfterSeconds.toString())
                    respondError(call, HttpStatusCode.TooManyRequests, "rate limit exceeded")
                    return@post
                }
            }
        }
        // Per-account rate limit before the upload is read: a limited request costs nothing
        // but the header. Applies to every live account (session and agent alike), keyed by
        // accountId, not by token. Off when userLimit is unset.
        userLimit?.let { lim ->
            val result = lim.allow(account.accountId)
            if (result is UserLimitResult.Refused) {
                call.response.headers.append("Retry-After", result.retryAfterSeconds.toString())
                respondError(call, HttpStatusCode.TooManyRequests, "rate limit exceeded")
                return@post
            }
        }
        // The framing headers are checked before any of the body is read (UploadGate.kt).
        val sent = call.request.headers
        uploadHeaderRefusal(sent.getAll("Content-Length").orEmpty(), sent.getAll("Transfer-Encoding").orEmpty(), maxRequestBodyBytes)
            ?.let { respondError(call, it.status, it.error); return@post }
        var readAudio: ByteArray? = null
        var tooLarge = false
        var rawLanguage: String? = null

        try {
            val multipart = call.readMultipart()
            multipart.forEachPart { part ->
                when {
                    part is PartData.FileItem && part.name == "file" -> {
                        val bytes = part.provider().readBuffer(MAX_AUDIO_BYTES + 1).readByteArray()
                        if (bytes.size > MAX_AUDIO_BYTES) tooLarge = true else readAudio = bytes
                    }
                    part is PartData.FormItem && part.name == "model" -> {
                        // accept and ignore: the configured downstream model serves every job
                    }
                    part is PartData.FormItem && part.name == "language" -> {
                        // The first language part counts; it is checked once the upload is read.
                        if (rawLanguage == null) rawLanguage = part.value
                    }
                }
                part.release()
            }
        } catch (e: java.io.IOException) {
            // An IOException while reading the upload is NOT a size overflow.
            // Only a real size overflow (bytes.size > MAX_AUDIO_BYTES) is 413.
            respondError(call, HttpStatusCode.InternalServerError, "the upload could not be read")
            return@post
        }

        // Read the collected fields once: the lambda above writes these vars, so they cannot be
        // smart-cast to non-null afterwards; the vals below can.
        val audio = readAudio
        val language = parseLanguage(rawLanguage)

        when {
            tooLarge -> {
                respondError(call, HttpStatusCode.PayloadTooLarge, "payload_too_large")
            }
            audio == null || audio.isEmpty() -> {
                respondError(call, HttpStatusCode.BadRequest, "the file part is required")
            }
            else -> {
                val code = (language as? LanguageChoice.Code)?.code
                val sealTarget: String? = when {
                    account.kind == "agent" -> {
                        val key = account.boxPubkey
                        if (key != null && key.isNotBlank() && SealTargetKey.isCanonical(key)) key else null
                    }
                    else -> null
                }
                val jobId = try {
                    store.enqueue(account.accountId, audio, code, sealTarget)
                } catch (gone: AccountGoneException) {
                    // Deleted while the upload arrived: the answer a dead token gets.
                    respondError(call, HttpStatusCode.Unauthorized, "unauthorized")
                    return@post
                } catch (full: QueueFullException) {
                    call.response.headers.append("Retry-After", QUEUE_FULL_RETRY_AFTER_SECONDS.toString())
                    respondError(call, queueFullStatus(full.cap), full.message.orEmpty().removePrefix("whisper-server: "))
                    return@post
                }
                wakeWorker()
                call.respondText(
                    "{\"job_id\":\"$jobId\",\"status\":\"queued\"}",
                    ContentType.Application.Json,
                    HttpStatusCode.Accepted,
                )
            }
        }
    }

    get("/v1/jobs/{job_id}") {
        // Auth first: the poll uses the read-only check (peek); a refused token is one plain 401,
        // an unavailable token check is one plain 503 ("unavailable"). The same body as a
        // not-live token, so the caller cannot tell which refusal happened.
        val account: AuthOutcome.Live = when (val auth = resolveAccount(call, tokenCheck::peek)) {
            is AuthOutcome.Refused -> {
                respondError(call, HttpStatusCode.Unauthorized, "unauthorized")
                return@get
            }
            is AuthOutcome.Unavailable -> {
                respondError(call, HttpStatusCode.ServiceUnavailable, "unavailable")
                return@get
            }
            is AuthOutcome.Live -> auth
        }
        // Per-agent-token limit (T19): only agent tokens are counted; session tokens are
        // never limited and create no counter.
        if (account.kind == "agent") {
            limit?.let { lim ->
                val result = lim.allow(account.token)
                if (result is LimitResult.Refused) {
                    call.response.headers.append("Retry-After", result.retryAfterSeconds.toString())
                    respondError(call, HttpStatusCode.TooManyRequests, "rate limit exceeded")
                    return@get
                }
            }
        }
        // Per-account poll rate limit (session tokens only): off when pollLimit is unset.
        // Agent tokens keep their own limit and are NOT counted here.
        if (account.kind != "agent") {
            pollLimit?.let { lim ->
                val result = lim.allow(account.accountId)
                if (result is UserLimitResult.Refused) {
                    call.response.headers.append("Retry-After", result.retryAfterSeconds.toString())
                    respondError(call, HttpStatusCode.TooManyRequests, "rate limit exceeded")
                    return@get
                }
            }
        }
        // The format is read here but validated only once the job is known: a refused token
        // still answers 401 and an unknown id still answers 404, so a caller learns nothing
        // about formats from a job it cannot reach. A job that exists answers 400 for any
        // value that is not json, srt or vtt, whatever its state; a valid srt or vtt on a job
        // that is not done answers that job's JSON status body.
        val format = parseJobFormat(call.request.queryParameters["format"])
        val jobId = call.parameters["job_id"]?.toLongOrNull()
        if (jobId == null) {
            respondError(call, HttpStatusCode.NotFound, UNKNOWN_OR_EXPIRED)
            return@get
        }
        val poll = store.fetch(jobId, account.accountId)
        if (poll is JobPoll.NotFound || poll is JobPoll.ResultGone) {
            respondError(call, HttpStatusCode.NotFound, UNKNOWN_OR_EXPIRED)
            return@get
        }
        if (format == null) {
            respondError(call, HttpStatusCode.BadRequest, "unknown format")
            return@get
        }
        when (poll) {
            is JobPoll.Pending -> {
                // queue_position is present only while the job is queued (ADR-052).
                val position = poll.position
                val tail = if (position == null) "" else ",\"queue_position\":$position"
                call.respondText("{\"status\":\"${poll.status.dbValue}\",\"result\":null$tail}", ContentType.Application.Json, HttpStatusCode.OK)
            }
            is JobPoll.Failed -> {
                call.respondText("{\"status\":\"failed\",\"result\":null,\"error\":${escapeJsonString(poll.error)}}", ContentType.Application.Json, HttpStatusCode.OK)
            }
            is JobPoll.Result -> {
                val rendered = renderJobBody(format, poll.text)
                if (rendered == null) {
                    // The stored result cannot be parsed, so no subtitle can be built from
                    // it; answer the JSON body this route has always answered. A result
                    // this module wrote always carries a non-blank text, so this cannot
                    // happen here.
                    call.respondText(doneResultBody(poll.text), ContentType.Application.Json, HttpStatusCode.OK)
                } else {
                    call.respondText(rendered.text, rendered.contentType, HttpStatusCode.OK)
                }
            }
            // The two not found states were answered above; this branch is a no-op that keeps
            // the when exhaustive.
            else -> Unit
        }
    }

    // Unauthenticated liveness (contract /health, security: []). It echoes the one startup-computed
    // value verbatim - escaped, never re-formatted here; that string is built once at startup and
    // passed in, so this route is a pure echo. The forwarder URL is deliberately not echoed: this
    // route is open, and the URL names where the internal inference engine lives.
    get("/health") {
        call.respondText(
            "{\"status\":\"ok\",\"uptime\":${escapeJsonString(uptime())}}",
            ContentType.Application.Json,
            HttpStatusCode.OK,
        )
    }

    // The forwarder check, read by sync-api through its health URL. The body holds one state word and
    // nothing else: never the forwarder URL, host, port or key. Like /health it needs no token, and the
    // proxy publishes exact health paths only, so this path is not published.
    get("/health/forwarder") {
        val check = forwarderHealth
        if (check == null) {
            respondError(call, HttpStatusCode.NotFound, "not_found")
            return@get
        }
        val state = check()
        call.respondText("{\"forwarder\":\"${state.wire}\"}", ContentType.Application.Json, HttpStatusCode.OK)
    }
}

/** The outcome of resolving the presented bearer token. `Refused` is one plain 401
 * (missing header, bad scheme, empty token, not-live token). `Unavailable` is the
 * token check itself failing: the route answers 503 and touches neither the upload
 * nor the job store. */
private sealed class AuthOutcome {
    data class Live(val accountId: Long, val token: String, val kind: String, val boxPubkey: String? = null) : AuthOutcome()
    object Refused : AuthOutcome()
    object Unavailable : AuthOutcome()
}

/**
 * What the presented token resolves to. The token comes from the Authorization header as
 * `Bearer <token>`; a missing header, a missing or empty token and a not-live token are all
 * Refused, so the caller sees one plain 401 and cannot tell which of the three happened. A
 * check that could not be made is Unavailable.
 */
private suspend fun resolveAccount(
    call: ApplicationCall,
    op: suspend (String) -> TokenAnswer,
): AuthOutcome {
    val header = call.request.headers["Authorization"] ?: return AuthOutcome.Refused
    // The scheme is "Bearer" (case-insensitive per RFC 9110); the token is everything after
    // it, trimmed. Any other scheme, a missing scheme, or an empty token is refused, so the
    // caller sees one plain 401 and cannot tell which of the four happened.
    val schemeEnd = header.indexOf(' ')
    if (schemeEnd <= 0) return AuthOutcome.Refused
    if (!header.substring(0, schemeEnd).equals("Bearer", ignoreCase = true)) return AuthOutcome.Refused
    val presented = header.substring(schemeEnd + 1).trim()
    if (presented.isEmpty()) return AuthOutcome.Refused
    return when (val answer = op(presented)) {
        is TokenAnswer.Live -> AuthOutcome.Live(answer.accountId, presented, answer.kind, answer.boxPubkey)
        is TokenAnswer.NotLive -> AuthOutcome.Refused
        is TokenAnswer.Unavailable -> AuthOutcome.Unavailable
    }
}

private suspend fun respondError(call: ApplicationCall, status: HttpStatusCode, message: String) {
    call.respondText("{\"error\":${escapeJsonString(message)}}", ContentType.Application.Json, status)
}
