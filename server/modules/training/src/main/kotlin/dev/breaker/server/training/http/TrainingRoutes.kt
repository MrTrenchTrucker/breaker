package dev.breaker.server.training.http

import dev.breaker.server.training.store.AccountGone
import dev.breaker.server.training.store.ModelLookup
import dev.breaker.server.training.store.PutSample
import dev.breaker.server.training.store.StartJob
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.store.wire
import dev.breaker.shared.api.SampleReceipt
import dev.breaker.shared.api.TrainingJob
import dev.breaker.shared.api.TrainingJobStatus
import dev.breaker.shared.api.TrainingKind
import dev.breaker.shared.api.training.TrainingContract
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.utils.io.readRemaining
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray

/** The ids of the contract: 1 to 64 letters, digits, underscore and hyphen. */
private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")

/** The fixed bodies of the contract's error answers. None echoes any input. */
internal object Errors {
    const val UNAUTHORIZED = """{"error":"unauthorized","message":"Invalid or missing user session token"}"""
    const val FORBIDDEN = """{"error":"forbidden","message":"User session token required; an agent token is refused"}"""
    const val UNAVAILABLE = """{"error":"unavailable","message":"The service is unavailable, try again later"}"""
    const val RATE_LIMITED = """{"error":"rate_limited","message":"Too many requests."}"""
    const val TOO_LARGE = """{"error":"payload_too_large","message":"Request body exceeds maximum allowed size"}"""
    const val BAD_KIND = """{"error":"bad_request","message":"kind is not wake or send"}"""
    const val BAD_SAMPLE_ID = """{"error":"bad_request","message":"sample_id is not 1 to 64 letters, digits, underscore or hyphen"}"""
    const val EMPTY_BODY = """{"error":"bad_request","message":"the body is empty"}"""
    const val BAD_JOB_ID = """{"error":"bad_request","message":"job_id is not 1 to 64 letters, digits, underscore or hyphen"}"""
    const val SAMPLES_FULL = """{"error":"conflict","message":"At most 20 samples per kind are kept"}"""
    const val JOB_NOT_FOUND = """{"error":"not_found","message":"Training job not found"}"""
    const val JOB_NOT_DONE = """{"error":"conflict","message":"The training job is not done"}"""
}

/** The six training operations of openapi.yaml and the unauthenticated health check. */
internal fun Route.trainingRoutes(
    store: TrainingStore,
    tokens: TokenCheck,
    limits: RateLimits?,
    wakeWorker: () -> Unit,
) {
    val gate = Gate(tokens, limits)

    get("/health") {
        call.respondText("""{"status":"ok"}""", ContentType.Application.Json, HttpStatusCode.OK)
    }

    put("/v1/training/samples/{kind}/{sample_id}") {
        val account = gate.admit(call, Bucket.UPLOAD, write = true) ?: return@put
        val kind = call.parameters["kind"]?.let(::kindOf)
            ?: return@put call.json(HttpStatusCode.BadRequest, Errors.BAD_KIND)
        val sampleId = call.parameters["sample_id"]?.takeIf { ID_PATTERN.matches(it) }
            ?: return@put call.json(HttpStatusCode.BadRequest, Errors.BAD_SAMPLE_ID)
        val declared = call.request.headers["Content-Length"]?.toLongOrNull()
        if (declared != null && declared > TrainingContract.MAX_SAMPLE_BYTES) {
            return@put call.json(HttpStatusCode.PayloadTooLarge, Errors.TOO_LARGE)
        }
        val body = try {
            call.receiveChannel().readRemaining(TrainingContract.MAX_SAMPLE_BYTES + 1L).readByteArray()
        } catch (_: IOException) {
            return@put call.json(HttpStatusCode.BadRequest, Errors.EMPTY_BODY)
        }
        if (body.size > TrainingContract.MAX_SAMPLE_BYTES) return@put call.json(HttpStatusCode.PayloadTooLarge, Errors.TOO_LARGE)
        if (body.isEmpty()) return@put call.json(HttpStatusCode.BadRequest, Errors.EMPTY_BODY)
        when (val put = guarded(call) { store.putSample(account, kind, sampleId, body) } ?: return@put) {
            is PutSample.Stored -> call.json(HttpStatusCode.OK, receiptJson(put.receipt))
            PutSample.Full -> call.json(HttpStatusCode.Conflict, Errors.SAMPLES_FULL)
        }
    }

    delete("/v1/training/samples") {
        val account = gate.admit(call, Bucket.DELETE, write = true) ?: return@delete
        guarded(call) { store.deleteSamples(account) } ?: return@delete
        call.respond(HttpStatusCode.NoContent)
    }

    post("/v1/training/jobs") {
        val account = gate.admit(call, Bucket.START, write = true) ?: return@post
        val started = guarded(call) { store.startJob(account) } ?: return@post
        when (started) {
            is StartJob.Created -> {
                wakeWorker()
                call.json(HttpStatusCode.Accepted, jobJson(TrainingJob(started.status.jobId, started.status.state)))
            }
            is StartJob.Existing -> call.json(HttpStatusCode.OK, jobJson(TrainingJob(started.status.jobId, started.status.state)))
        }
    }

    get("/v1/training/jobs/{job_id}") {
        val account = gate.admit(call, Bucket.READ, write = false) ?: return@get
        val jobId = call.parameters["job_id"]?.takeIf { ID_PATTERN.matches(it) }
            ?: return@get call.json(HttpStatusCode.BadRequest, Errors.BAD_JOB_ID)
        val status = guarded(call) { Found(store.jobStatus(account, jobId)) } ?: return@get
        val found = status.value ?: return@get call.json(HttpStatusCode.NotFound, Errors.JOB_NOT_FOUND)
        call.json(HttpStatusCode.OK, statusJson(found))
    }

    get("/v1/training/jobs/{job_id}/model") {
        val account = gate.admit(call, Bucket.READ, write = false) ?: return@get
        val jobId = call.parameters["job_id"]?.takeIf { ID_PATTERN.matches(it) }
            ?: return@get call.json(HttpStatusCode.BadRequest, Errors.BAD_JOB_ID)
        // The kind is accepted and checked; both kinds answer the same one combined model.
        val kindText = call.request.queryParameters["kind"]
        if (kindText != null && kindOf(kindText) == null) return@get call.json(HttpStatusCode.BadRequest, Errors.BAD_KIND)
        when (val model = guarded(call) { store.model(account, jobId) } ?: return@get) {
            ModelLookup.NotFound -> call.json(HttpStatusCode.NotFound, Errors.JOB_NOT_FOUND)
            ModelLookup.NotDone -> call.json(HttpStatusCode.Conflict, Errors.JOB_NOT_DONE)
            is ModelLookup.Found -> {
                call.response.header(TrainingContract.HEADER_MODEL_SHA256, model.sha256)
                call.response.header(TrainingContract.HEADER_MODEL_SIZE_BYTES, model.sizeBytes.toString())
                call.response.header(TrainingContract.HEADER_MODEL_SAMPLES_USED, model.samplesUsed.toString())
                call.respondBytes(model.bytes, ContentType.Application.OctetStream, HttpStatusCode.OK)
            }
        }
    }

    delete("/v1/training/model") {
        val account = gate.admit(call, Bucket.DELETE, write = true) ?: return@delete
        guarded(call) { store.deleteModel(account) } ?: return@delete
        call.respond(HttpStatusCode.NoContent)
    }
}

/** Wraps a nullable answer so "no such job" and "the store failed" stay apart. */
private class Found<T>(val value: T?)

/**
 * The token and limit gate in front of every training operation: 401 for no or a dead token,
 * 403 for a live token that is not a user session (an agent token), 503 when the check cannot be
 * made, 429 when the account's bucket is spent. Answers the account id, or null once it has
 * answered the call itself. A write moves the session's idle expiry (use); a read does not (peek).
 */
private class Gate(private val tokens: TokenCheck, private val limits: RateLimits?) {
    suspend fun admit(call: ApplicationCall, bucket: Bucket, write: Boolean): Long? {
        val token = bearer(call)
        if (token == null) {
            call.json(HttpStatusCode.Unauthorized, Errors.UNAUTHORIZED)
            return null
        }
        val answer = if (write) tokens.use(token) else tokens.peek(token)
        val live = when (answer) {
            TokenAnswer.NotLive -> {
                call.json(HttpStatusCode.Unauthorized, Errors.UNAUTHORIZED)
                return null
            }
            TokenAnswer.Unavailable -> {
                call.json(HttpStatusCode.ServiceUnavailable, Errors.UNAVAILABLE)
                return null
            }
            is TokenAnswer.Live -> answer
        }
        if (live.kind != SESSION_KIND) {
            call.json(HttpStatusCode.Forbidden, Errors.FORBIDDEN)
            return null
        }
        val limited = limits?.allow(bucket, live.accountId)
        if (limited is LimitAnswer.Refused) {
            call.response.header("Retry-After", limited.retryAfterSeconds.toString())
            call.json(HttpStatusCode.TooManyRequests, Errors.RATE_LIMITED)
            return null
        }
        return live.accountId
    }

    private fun bearer(call: ApplicationCall): String? {
        val header = call.request.headers["Authorization"] ?: return null
        val space = header.indexOf(' ')
        if (space <= 0 || !header.substring(0, space).equals("Bearer", ignoreCase = true)) return null
        return header.substring(space + 1).trim().takeIf { it.isNotEmpty() }
    }

    private companion object {
        const val SESSION_KIND = "session"
    }
}

/**
 * Runs a store call; a failure other than cancellation answers 503 with the fixed body and null. An
 * account that is gone answers the 401 of a dead token.
 */
private suspend fun <T : Any> guarded(call: ApplicationCall, block: suspend () -> T): T? =
    try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: AccountGone) {
        call.json(HttpStatusCode.Unauthorized, Errors.UNAUTHORIZED)
        null
    } catch (_: Exception) {
        call.json(HttpStatusCode.ServiceUnavailable, Errors.UNAVAILABLE)
        null
    }

private suspend fun ApplicationCall.json(status: HttpStatusCode, body: String) {
    respondText(body, ContentType.Application.Json, status)
}

/** Only the exact lower-case wire words; "WAKE" or "Wake" is not a kind. */
private fun kindOf(text: String): TrainingKind? = TrainingKind.entries.firstOrNull { it.wire() == text }

internal fun receiptJson(r: SampleReceipt): String =
    """{"sample_id":"${r.sampleId}","kind":"${r.kind.wire()}","size_bytes":${r.sizeBytes},"count":${r.count}}"""

internal fun jobJson(s: TrainingJob): String = """{"job_id":"${s.jobId}","state":"${s.state.wire()}"}"""

internal fun statusJson(s: TrainingJobStatus): String {
    val failure = s.failure?.let { ""","failure":"${it.wire()}"""" } ?: ""
    return """{"job_id":"${s.jobId}","state":"${s.state.wire()}"$failure}"""
}
