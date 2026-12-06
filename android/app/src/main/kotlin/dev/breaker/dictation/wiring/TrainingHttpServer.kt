package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingLimits
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState
import dev.breaker.shared.api.training.TrainingContract
import java.io.IOException

/**
 * The training client's [TrainingServer] over the app's [HttpTransport]: the six training operations of
 * the shared contract (`/v1/training/`, openapi.yaml), with the user's session token.
 *
 * The address and the token of a call are read ONCE per call from [addressedSession] and never kept. With
 * no addressed session the call is not made: a blank configured address ([serverUrl]) is
 * [TrainingResult.NoServer], any other is [TrainingResult.NotSignedIn]. The status codes map as the
 * contract says: 401 NotSignedIn; 400, 403, 404 and 409 Refused; 413 TooLarge; 429 and any 5xx
 * Unavailable; any other code Refused. A connection problem is Network; a refusal of the http module is
 * Refused, except a reply over its cap, which is TooLarge. A sample id, a job id or a sample size that the
 * contract would refuse is refused here before any call. The token, the body and the address never reach
 * a log, an exception message or a string form (http card rule).
 */
internal class TrainingHttpServer(
    private val transport: HttpTransport,
    private val serverUrl: () -> String,
    private val addressedSession: () -> AddressedSession?,
    private val limits: CallLimits = DEFAULT_LIMITS,
    private val modelLimits: CallLimits = MODEL_LIMITS,
) : TrainingServer {

    override fun uploadSample(kind: PhraseKind, sampleId: String, wav: ByteArray): TrainingResult<Unit> {
        if (!validId(sampleId) || wav.isEmpty()) return TrainingResult.Refused
        if (wav.size > TrainingLimits.MAX_UPLOAD_BYTES) return TrainingResult.TooLarge
        return call(CallMethod.PUT, "/v1/training/samples/" + kindWord(kind) + "/" + sampleId, wav, OCTETS) { status, _ ->
            if (status == 200) TrainingResult.Ok(Unit) else null
        }
    }

    override fun startJob(): TrainingResult<JobId> =
        call(CallMethod.POST, "/v1/training/jobs", null, null) { status, body ->
            if (status != 200 && status != 202) return@call null
            val job = TrainingJobJson.job(body) ?: return@call TrainingResult.Refused
            if (validId(job.jobId)) TrainingResult.Ok(JobId(job.jobId)) else TrainingResult.Refused
        }

    override fun jobStatus(job: JobId): TrainingResult<JobStatus> {
        if (!validId(job.value)) return TrainingResult.Refused
        return call(CallMethod.GET, "/v1/training/jobs/" + job.value, null, null) { status, body ->
            if (status != 200) return@call null
            val read = TrainingJobJson.status(body) ?: return@call TrainingResult.Refused
            if (read.jobId != job.value) return@call TrainingResult.Refused
            TrainingResult.Ok(
                when (read.state) {
                    TrainingJobState.QUEUED -> JobStatus.Queued
                    TrainingJobState.RUNNING -> JobStatus.Running
                    TrainingJobState.DONE -> JobStatus.Done
                    TrainingJobState.FAILED -> JobStatus.Failed(
                        if (read.failure == TrainingJobFailure.TOO_FEW_SAMPLES) JobFailure.TOO_FEW_SAMPLES else JobFailure.TRAINING_ERROR,
                    )
                },
            )
        }
    }

    override fun downloadModel(job: JobId, kind: PhraseKind): TrainingResult<ModelReply> {
        if (!validId(job.value)) return TrainingResult.Refused
        val session = sessionOrNull() ?: return noSession()
        val request = request(CallMethod.GET, session, "/v1/training/jobs/" + job.value + "/model?kind=" + kindWord(kind), null, null, modelLimits)
        return try {
            transport.open(request).use { reply ->
                if (reply.status != 200) return mapped(reply.status)
                val sha = single(reply.headers, TrainingContract.HEADER_MODEL_SHA256) ?: return TrainingResult.Refused
                val size = digits(single(reply.headers, TrainingContract.HEADER_MODEL_SIZE_BYTES))?.toLongOrNull() ?: return TrainingResult.Refused
                val used = digits(single(reply.headers, TrainingContract.HEADER_MODEL_SAMPLES_USED))?.toIntOrNull() ?: return TrainingResult.Refused
                if (size > TrainingLimits.MAX_MODEL_BYTES) return TrainingResult.TooLarge
                TrainingResult.Ok(ModelReply(sha, size, used, reply.body.readBytes()))
            }
        } catch (e: HttpRefusal) {
            refusal(e)
        } catch (e: IOException) {
            TrainingResult.Network
        }
    }

    override fun deleteMySamples(): TrainingResult<Unit> = delete("/v1/training/samples")

    override fun deleteMyModel(): TrainingResult<Unit> = delete("/v1/training/model")

    private fun delete(path: String): TrainingResult<Unit> =
        call(CallMethod.DELETE, path, null, null) { status, _ -> if (status == 204) TrainingResult.Ok(Unit) else null }

    /** One send call: [ok] reads a success, or answers null for a status it does not take, which is then mapped. */
    private fun <T> call(
        method: CallMethod,
        path: String,
        body: ByteArray?,
        contentType: String?,
        ok: (Int, ByteArray) -> TrainingResult<T>?,
    ): TrainingResult<T> {
        val session = sessionOrNull() ?: return noSession()
        return try {
            val reply = transport.send(request(method, session, path, body, contentType, limits))
            ok(reply.status, reply.body) ?: mapped(reply.status)
        } catch (e: HttpRefusal) {
            refusal(e)
        } catch (e: IOException) {
            TrainingResult.Network
        }
    }

    private fun request(method: CallMethod, session: AddressedSession, path: String, body: ByteArray?, contentType: String?, callLimits: CallLimits): CallRequest {
        val headers = ArrayList<Pair<String, String>>(2)
        headers.add("Authorization" to "Bearer " + session.session.token)
        if (contentType != null) headers.add("Content-Type" to contentType)
        return CallRequest(method, session.base + path, headers, body, callLimits)
    }

    private fun sessionOrNull(): AddressedSession? = addressedSession()?.takeIf { it.base.isNotBlank() }

    private fun noSession(): TrainingResult<Nothing> =
        if (serverUrl().isBlank()) TrainingResult.NoServer else TrainingResult.NotSignedIn

    private fun mapped(status: Int): TrainingResult<Nothing> = when {
        status == 401 -> TrainingResult.NotSignedIn
        status == 413 -> TrainingResult.TooLarge
        status == 429 || status in 500..599 -> TrainingResult.Unavailable
        else -> TrainingResult.Refused
    }

    private fun refusal(e: HttpRefusal): TrainingResult<Nothing> =
        if (e.reason == HttpRefusalReason.REPLY_TOO_LARGE) TrainingResult.TooLarge else TrainingResult.Refused

    override fun toString(): String = "TrainingHttpServer"

    companion object {
        private const val OCTETS = "application/octet-stream"

        /** 10 s to connect and 30 s to read, as the auth and sync calls; a reply of 64 KiB holds any JSON answer or error. */
        private val DEFAULT_LIMITS = CallLimits(10_000, 30_000, 65_536L)

        /** The model download: the same timeouts, and the contract's 32 MiB model cap as the reply cap. */
        private val MODEL_LIMITS = CallLimits(10_000, 30_000, TrainingLimits.MAX_MODEL_BYTES)

        /** The contract's pattern for a sample id and a job id: 1 to 64 ASCII letters, digits, '_' and '-'. */
        fun validId(id: String): Boolean =
            id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

        private fun kindWord(kind: PhraseKind): String = when (kind) {
            PhraseKind.WAKE -> "wake"
            PhraseKind.SEND -> "send"
        }

        /** The one value of header [name], matched without regard to case; null when it is missing or repeated. */
        private fun single(headers: List<Pair<String, String>>, name: String): String? =
            headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second.trim() }.singleOrNull()

        /** [text] when it is 1 to 10 ASCII digits, else null: no sign, no space, no other script. */
        private fun digits(text: String?): String? =
            text?.takeIf { it.length in 1..10 && it.all { c -> c in '0'..'9' } }
    }
}
