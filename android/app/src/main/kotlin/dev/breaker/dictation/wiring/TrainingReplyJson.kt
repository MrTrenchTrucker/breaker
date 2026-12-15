package dev.breaker.dictation.wiring

import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState

/**
 * Reads the two small JSON replies of the training operations: a started job (`job_id`, `state`) and a job's status
 * (`job_id`, `state`, and `failure` exactly when the state is failed). Nothing else of a reply is read.
 *
 * A reply is one flat object whose values are short strings, numbers, true, false or null; a string value holds only
 * letters, digits, underscore and hyphen, which every id and every word of these two replies does. Anything else
 * (nesting, an escape, a longer text, a repeated name, a body over 4,096 bytes) is not a reply and answers null, so
 * the caller can answer unavailable. A name the phone does not use is ignored, so a field added later does not break
 * the phone. No text of a reply is kept or printed.
 */
internal object TrainingReplyJson {
    private const val MAX_BODY_BYTES: Int = 4_096
    private const val VALUE = "(?:\"([A-Za-z0-9_-]{0,64})\"|-?[0-9]{1,18}|true|false|null)"
    private const val PAIR = "\"[A-Za-z_]{1,32}\"\\s*:\\s*$VALUE"
    private val whole = Regex("^\\s*\\{\\s*(?:$PAIR(?:\\s*,\\s*$PAIR)*)?\\s*\\}\\s*$")
    private val one = Regex("\"([A-Za-z_]{1,32})\"\\s*:\\s*$VALUE")

    /** The id pattern of the contract: 1 to 64 letters, digits, underscore and hyphen. */
    private val idPattern = Regex("^[A-Za-z0-9_-]{1,64}$")

    /** True when [text] is an id the contract allows in a path. */
    fun isId(text: String): Boolean = idPattern.matches(text)

    /** The string fields of a flat reply, or null when the body is not one. Number, boolean and null values are left out. */
    fun fields(body: ByteArray): Map<String, String>? {
        if (body.size > MAX_BODY_BYTES) return null
        val text = String(body, Charsets.UTF_8)
        if (!whole.matches(text)) return null
        val found: MutableMap<String, String> = LinkedHashMap()
        val names: MutableSet<String> = HashSet()
        for (match in one.findAll(text)) {
            if (!names.add(match.groupValues[1])) return null
            val value: String? = match.groups[2]?.value
            if (value != null) found[match.groupValues[1]] = value
        }
        return found
    }

    /** The id of a started job, or null when the reply is not a job with an id and a known state. */
    fun job(body: ByteArray): JobId? {
        val reply = fields(body) ?: return null
        val id = reply["job_id"] ?: return null
        if (!isId(id) || TrainingJobState.fromString(reply["state"] ?: return null) == null) return null
        return JobId(id)
    }

    /** The status of the job [expected], or null when the reply is not the status of that job. */
    fun status(body: ByteArray, expected: String): JobStatus? {
        val reply = fields(body) ?: return null
        if (reply["job_id"] != expected) return null
        val state = TrainingJobState.fromString(reply["state"] ?: return null) ?: return null
        val failure: String? = reply["failure"]
        if ((state == TrainingJobState.FAILED) != (failure != null)) return null
        return when (state) {
            TrainingJobState.QUEUED -> JobStatus.Queued
            TrainingJobState.RUNNING -> JobStatus.Running
            TrainingJobState.DONE -> JobStatus.Done
            TrainingJobState.FAILED -> failedOf(failure)
        }
    }

    private fun failedOf(text: String?): JobStatus? = when (text?.let { TrainingJobFailure.fromString(it) }) {
        TrainingJobFailure.TOO_FEW_SAMPLES -> JobStatus.Failed(JobFailure.TOO_FEW_SAMPLES)
        TrainingJobFailure.TRAINING_ERROR -> JobStatus.Failed(JobFailure.TRAINING_ERROR)
        null -> null
    }
}
