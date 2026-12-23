package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingLimits
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer
import dev.breaker.shared.api.training.TrainingContract
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * The training server port over the app's HTTP transport and the signed-in session (the six operations of the
 * shared contract). Every call is blocking and the caller owns the thread. Built and unit-tested against a scripted
 * transport, not tried on a phone or against a live trainer.
 *
 * [session] gives the address and the bearer of ONE call together; it is read once for each call that is sent and
 * neither is kept, so no field of this class holds a token. The start call sends an empty body, so the request has a
 * length of zero. With no session the answer is NotSignedIn, or NoServer when [serverConfigured]
 * says no server address is set; nothing is sent. A sample id or a job id that breaks the contract's id pattern, an
 * empty sample, and a sample over the upload cap are answered before anything is sent. An unexpected status and a
 * reply that cannot be read answer Unavailable. An upload is Ok only when a 200 carries the server's receipt for that
 * very sample ([TrainingReplyJson.isReceipt]): the caller deletes the phone's copy on an Ok, and a sign-in page of a
 * network or a proxy can answer 200 too. The status of every other reply answers as the contract says
 * ([trainingFailureOf]). A connection problem answers Network. The text of an error reply is never read, and no header
 * or body reaches a message, a log or [toString].
 *
 * The model is downloaded only when the server address is https, and is otherwise refused before anything is sent: it is
 * parsed by native code and its checksum comes from the same server, so over plain http it has no integrity. Every
 * other call, a sample upload included, follows the address the user configured, plain http included.
 *
 * The model comes through the transport's open call, because it can be larger than the send call's reply cap; it is
 * read up to [modelCap] bytes. The size, digest and count it declares are NOT trusted here: the training client
 * checks them before anything is installed.
 */
internal class HttpTrainingServer(
    private val transport: HttpTransport,
    private val session: () -> AddressedSession?,
    private val serverConfigured: () -> Boolean,
    private val modelCap: Long = TrainingLimits.MAX_MODEL_BYTES,
) : TrainingServer {

    override fun uploadSample(kind: PhraseKind, sampleId: String, wav: ByteArray): TrainingResult<Unit> {
        if (!TrainingReplyJson.isId(sampleId) || wav.isEmpty()) return TrainingResult.Refused
        if (wav.size > TrainingLimits.MAX_UPLOAD_BYTES) return TrainingResult.TooLarge
        val path = "/v1/training/samples/${wireKind(kind)}/$sampleId"
        return answer(CallMethod.PUT, path, wav, true, TrainingResult.Unavailable) { reply ->
            when {
                reply.status != STATUS_OK -> trainingFailureOf(reply.status)
                TrainingReplyJson.isReceipt(reply.body, sampleId, wireKind(kind), wav.size) -> TrainingResult.Ok(Unit)
                else -> TrainingResult.Unavailable
            }
        }
    }

    override fun startJob(): TrainingResult<JobId> =
        answer(CallMethod.POST, "/v1/training/jobs", ByteArray(0), false) { reply ->
            if (reply.status != STATUS_OK && reply.status != STATUS_ACCEPTED) {
                trainingFailureOf(reply.status)
            } else {
                TrainingReplyJson.job(reply.body)?.let { TrainingResult.Ok(it) } ?: TrainingResult.Unavailable
            }
        }

    override fun jobStatus(job: JobId): TrainingResult<JobStatus> {
        if (!TrainingReplyJson.isId(job.value)) return TrainingResult.Refused
        return answer(CallMethod.GET, "/v1/training/jobs/${job.value}", null, false) { reply ->
            if (reply.status != STATUS_OK) {
                trainingFailureOf(reply.status)
            } else {
                TrainingReplyJson.status(reply.body, job.value)?.let { TrainingResult.Ok(it) } ?: TrainingResult.Unavailable
            }
        }
    }

    override fun downloadModel(job: JobId, kind: PhraseKind): TrainingResult<ModelReply> {
        if (!TrainingReplyJson.isId(job.value)) return TrainingResult.Refused
        val addressed: AddressedSession = addressedOrNull() ?: return notOffered()
        if (!addressed.base.startsWith("https://", ignoreCase = true)) return TrainingResult.Refused
        val path = "/v1/training/jobs/${job.value}/model?kind=${wireKind(kind)}"
        val request = requestOf(CallMethod.GET, addressed, path, null, false, CallLimits(CONNECT_MS, READ_MS, modelCap))
        return try {
            transport.open(request).use { reply ->
                if (reply.status != STATUS_OK) return trainingFailureOf(reply.status)
                val declared: ModelHeaders = ModelHeaders.of(reply.headers) ?: return TrainingResult.Unavailable
                val bytes: ByteArray = readUpTo(reply.body, modelCap) ?: return TrainingResult.TooLarge
                TrainingResult.Ok(ModelReply(declared.sha256, declared.sizeBytes, declared.samplesUsed, bytes))
            }
        } catch (e: HttpRefusal) {
            refusalOf(e)
        } catch (e: IOException) {
            TrainingResult.Network
        }
    }

    override fun deleteMySamples(): TrainingResult<Unit> = deleteAt("/v1/training/samples")

    override fun deleteMyModel(): TrainingResult<Unit> = deleteAt("/v1/training/model")

    override fun toString(): String = "HttpTrainingServer"

    private fun deleteAt(path: String): TrainingResult<Unit> =
        answer(CallMethod.DELETE, path, null, false) { reply ->
            if (reply.status == STATUS_NO_CONTENT) TrainingResult.Ok(Unit) else trainingFailureOf(reply.status)
        }

    /**
     * Sends one small call and turns its reply into the typed answer; [read] runs only on a reply that came. A reply
     * over the reply cap is not read to its end and answers [longReply]. For an upload that is Unavailable: TooLarge
     * would say that the server refused the recording.
     */
    private fun <T> answer(
        method: CallMethod,
        path: String,
        body: ByteArray?,
        octet: Boolean,
        longReply: TrainingResult<Nothing> = TrainingResult.TooLarge,
        read: (BytesReply) -> TrainingResult<T>,
    ): TrainingResult<T> {
        val addressed: AddressedSession = addressedOrNull() ?: return notOffered()
        val request = requestOf(method, addressed, path, body, octet, CallLimits(CONNECT_MS, READ_MS, SMALL_REPLY_BYTES))
        return try {
            read(transport.send(request))
        } catch (e: HttpRefusal) {
            if (e.reason == HttpRefusalReason.REPLY_TOO_LARGE) longReply else refusalOf(e)
        } catch (e: IOException) {
            TrainingResult.Network
        }
    }

    /** The session of this call, or null when there is none or its address is blank. */
    private fun addressedOrNull(): AddressedSession? {
        val addressed: AddressedSession? = session()
        return if (addressed == null || addressed.base.isBlank()) null else addressed
    }

    /** No session and no address: no server is set, or the user is not signed in. */
    private fun notOffered(): TrainingResult<Nothing> =
        if (serverConfigured() && session() == null) TrainingResult.NotSignedIn else TrainingResult.NoServer

    private fun requestOf(
        method: CallMethod,
        addressed: AddressedSession,
        path: String,
        body: ByteArray?,
        octet: Boolean,
        limits: CallLimits,
    ): CallRequest {
        val headers: MutableList<Pair<String, String>> = ArrayList()
        headers.add("Authorization" to "Bearer " + addressed.session.token)
        if (octet) headers.add("Content-Type" to "application/octet-stream")
        return CallRequest(method, addressed.base + path, headers, body, limits)
    }

    private fun wireKind(kind: PhraseKind): String = kind.name.lowercase()

    /** A rule of the transport refused the call or the reply; it is not evidence that the server is unreachable. */
    private fun refusalOf(refusal: HttpRefusal): TrainingResult<Nothing> = when (refusal.reason) {
        HttpRefusalReason.REPLY_TOO_LARGE -> TrainingResult.TooLarge
        HttpRefusalReason.LENGTH_MISMATCH -> TrainingResult.Network
        HttpRefusalReason.NOT_HTTPS -> TrainingResult.Refused
        HttpRefusalReason.BAD_HEADER -> TrainingResult.Refused
    }

    /** Reads [input] to its end, or null when it holds more than [cap] bytes. */
    private fun readUpTo(input: InputStream, cap: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read: Int = input.read(buffer)
            if (read < 0) return out.toByteArray()
            total += read
            if (total > cap) return null
            out.write(buffer, 0, read)
        }
    }

    private companion object {
        const val STATUS_OK: Int = 200
        const val STATUS_ACCEPTED: Int = 202
        const val STATUS_NO_CONTENT: Int = 204
        const val CONNECT_MS: Int = 10_000
        const val READ_MS: Int = 30_000
        const val SMALL_REPLY_BYTES: Long = 65_536L
        const val BUFFER_BYTES: Int = 65_536
    }
}

/**
 * The answer the contract names for a reply status that is not the call's own success: 401 is NotSignedIn; 400, 403,
 * 404 and 409 are Refused; 413 is TooLarge; 429 and 503, and any status the contract does not list, are Unavailable.
 */
internal fun trainingFailureOf(status: Int): TrainingResult<Nothing> = when (status) {
    401 -> TrainingResult.NotSignedIn
    400, 403, 404, 409 -> TrainingResult.Refused
    413 -> TrainingResult.TooLarge
    else -> TrainingResult.Unavailable
}

/** The three headers of a model reply, as the server declares them. Nothing here is checked yet. */
internal class ModelHeaders private constructor(val sha256: String, val sizeBytes: Long, val samplesUsed: Int) {
    companion object {
        /** The declared values, or null when a header is missing, repeated, or not a number where one is due. */
        fun of(headers: List<Pair<String, String>>): ModelHeaders? {
            val sha = single(headers, TrainingContract.HEADER_MODEL_SHA256) ?: return null
            val size = single(headers, TrainingContract.HEADER_MODEL_SIZE_BYTES) ?: return null
            val used = single(headers, TrainingContract.HEADER_MODEL_SAMPLES_USED) ?: return null
            if (!digits(size) || !digits(used)) return null
            return ModelHeaders(sha.trim(), size.trim().toLongOrNull() ?: return null, used.trim().toIntOrNull() ?: return null)
        }

        private fun single(headers: List<Pair<String, String>>, name: String): String? {
            val values = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
            return if (values.size == 1) values[0] else null
        }

        private fun digits(text: String): Boolean = text.trim().let { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
    }
}
