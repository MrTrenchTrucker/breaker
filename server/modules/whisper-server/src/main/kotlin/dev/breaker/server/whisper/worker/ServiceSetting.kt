package dev.breaker.server.whisper.worker

import java.net.URI
import java.time.Duration
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What one question to sync-api about the saved transcription service gave. */
internal sealed class StoredSetting {
    /** sync-api answered that no service is saved. Only this opens the way to the environment's service. */
    object NothingSaved : StoredSetting()

    class Saved(val baseUrl: String, val enabled: Boolean, val apiKey: String?) : StoredSetting() {
        // The key must never reach a log line or a failure text through string conversion.
        override fun toString(): String =
            "StoredSetting.Saved(baseUrl=$baseUrl, enabled=$enabled, apiKey=${if (apiKey == null) "null" else "<redacted>"})"
    }

    /** Anything else: no answer, a refusal, or an answer that cannot be read. */
    object NoAnswer : StoredSetting()
}

/** One question to sync-api. It never throws for a failed question: that is [StoredSetting.NoAnswer]. */
internal fun interface SettingReader {
    suspend fun read(): StoredSetting
}

/** What the setting means for a job or a check. */
internal sealed class ServiceAnswer {
    /** Address and key are one value, so the key of one service never travels to the address of another. */
    class Use(val target: DownstreamConfig) : ServiceAnswer()

    object SwitchedOff : ServiceAnswer()

    /** sync-api has not answered since the start, so nobody can say which service the admin wants. */
    object Unknown : ServiceAnswer()
}

/**
 * The transcription service in use. A saved service wins; [environment] counts only while sync-api answers that
 * nothing is saved. When sync-api does not answer, the last known setting stays: falling back to [environment]
 * would send audio to a service the admin has replaced.
 *
 * An answer is kept for [KEEP], a failed question too, so a sync-api that hangs is not waited for at every job.
 * Questions are asked one at a time; a job that waits meanwhile gets the answer of the one that asked. [nanos] is a
 * source that never goes backwards. The setting lives in memory only.
 */
internal class ServiceSetting(
    private val reader: SettingReader,
    private val environment: DownstreamConfig,
    private val nanos: () -> Long,
) {
    private class Kept(val answer: ServiceAnswer, val atNanos: Long)

    private val turn = Mutex()

    // Read and written only while [turn] is held.
    private var kept: Kept? = null

    /** The setting for a job: not older than [KEEP]. */
    suspend fun current(): ServiceAnswer = turn.withLock {
        val held = kept
        if (held != null && nanos() - held.atNanos < KEEP.toNanos()) held.answer else ask()
    }

    /** The setting for a check: asked for at this moment, and kept for the jobs that follow. */
    suspend fun fresh(): ServiceAnswer = turn.withLock { ask() }

    /** True only when the admin has switched the service off. With an unknown setting a dictation is taken and waits. */
    suspend fun isSwitchedOff(): Boolean = current() is ServiceAnswer.SwitchedOff

    private suspend fun ask(): ServiceAnswer {
        val answer: ServiceAnswer = when (val stored = reader.read()) {
            is StoredSetting.NothingSaved -> ServiceAnswer.Use(environment)
            is StoredSetting.Saved -> if (stored.enabled) ServiceAnswer.Use(targetOf(stored)) else ServiceAnswer.SwitchedOff
            is StoredSetting.NoAnswer -> kept?.answer ?: ServiceAnswer.Unknown
        }
        kept = Kept(answer, nanos())
        return answer
    }

    // The one place that marks a target as checked: what is typed on a page is guarded, the environment's own
    // address is not. Model, timeouts and the word flag stay the environment's.
    private fun targetOf(saved: StoredSetting.Saved): DownstreamConfig =
        environment.copy(baseUrl = saved.baseUrl, apiKey = saved.apiKey, checked = true)

    companion object {
        val KEEP: Duration = Duration.ofSeconds(10)
    }
}

/**
 * The address to call for [path] at this service, or null when it must not be called. Only a [DownstreamConfig.checked]
 * service is guarded: a literal address the rule refuses is null, and a name is spelled so that the resolver checks
 * it. An address that cannot be read is an IllegalArgumentException.
 */
internal fun DownstreamConfig.callAddress(path: String): URI? {
    val uri = URI.create("${baseUrl.trimEnd('/')}$path")
    if (!checked) return uri
    return if (refusesLiteralHost(uri)) null else checkedSpelling(uri)
}
