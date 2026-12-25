package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.SystemClockAdapter
import dev.breaker.dictation.stt.ondevice.ModelMessages
import dev.breaker.dictation.stt.ondevice.ModelSource
import dev.breaker.dictation.stt.ondevice.ServerModelEndpoint
import dev.breaker.dictation.stt.ondevice.SourceReason
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.shared.models.ModelEntry
import java.util.concurrent.atomic.AtomicReference

/**
 * Where the models of ONE downloader come from: the user's own server when an [address] is set, else GitHub.
 *
 * With several saved addresses the one in use can change at any moment. So the address is read once, at the start of
 * each [resolve], and held in [endpoint] until the next one: the source is asked at the same server the file is then
 * fetched from. A downloader runs one download at a time, so two downloads never share the held address; the speech
 * models and the voice phrases have a [ModelSources] each.
 *
 * [sourceOver] makes the question for an endpoint; the default asks the speech module's [ModelSource]. [now] is the
 * wall clock in milliseconds: it goes on while the phone sleeps, so a wait named in a refusal ends on time.
 */
class ModelSources(
    private val address: () -> String,
    sourceOver: (ServerModelEndpoint) -> (ModelEntry) -> SourceResult = { endpoint -> ModelSource(endpoint)::resolve },
    private val now: () -> Long = SystemClockAdapter::nowEpochMillis,
) {
    private val held = AtomicReference<String?>(null)

    /** The server of the download that runs, for its fetch; no address before the first [resolve]. */
    val endpoint: ServerModelEndpoint = ServerModelEndpoint { held.get() }

    private val source: (ModelEntry) -> SourceResult = sourceOver(endpoint)

    /** The source line of each model, by id: of the download that runs, else of the copy it left. In memory only. */
    private val lines = AtomicReference<Map<String, String>>(emptyMap())

    /** The request that runs, with the line its model had before it; null while none runs. */
    private val request = AtomicReference<Request?>(null)

    private class Request(val id: String, val before: String?)

    /** What the app said when the last request installed nothing; null when there is nothing to say. In memory only. */
    private val refused = AtomicReference<KeptRefusal?>(null)

    /** Reads the address, holds it for this download and asks where [entry] comes from. Blocks: never on the main thread. */
    fun resolve(entry: ModelEntry): SourceResult {
        held.set(
            try {
                originOf(address())
            } catch (e: Exception) {
                null // settings that cannot be read hold no address
            },
        )
        return source(entry)
    }

    /** The source of the model [id] is being asked for: from now until [started] nothing names one, and no refusal stands. */
    fun asked(id: String) {
        refused.set(null)
        request.set(Request(id, lineFor(id)))
        put(id, null)
    }

    /** The download of the model [id] begins, with the bytes [from] names. */
    fun started(id: String, from: SourceResult.Resolved) = put(id, ModelMessages.sourceLine(from.pin.source, from.fellBack))

    /**
     * The request is over. A model that was [installed] keeps its new line. After any other end the copy on the phone
     * is the one from before, so its line is back, and [why], the app's sentence, is kept for [refusalFor]. Nothing
     * happens when no request runs.
     */
    fun ended(installed: Boolean, why: String? = null) {
        val over = request.getAndSet(null) ?: return
        if (installed) return
        put(over.id, over.before)
        refused.set(why?.let { KeptRefusal(over.id, it, now()) })
    }

    /**
     * Why the model [id] was not downloaded, in the app's words: the refusal, or the ask on mobile data. It stands from
     * the end of that request to the start of the next one, for any model, however often a screen is closed and opened.
     */
    fun refusalFor(id: String): String? = refused.get()?.takeIf { it.id == id }?.at(now())

    /** The refusal of the model [id] is not kept any longer, and a press is no yes to an ask that is gone. */
    fun forget(id: String) {
        refused.updateAndGet { kept -> kept.takeIf { it?.id != id } }
    }

    /** [port], with this added: a model that it removed has no refusal left. */
    fun forgettingDeleted(port: ModelDeletePort): ModelDeletePort = ModelDeletePort { id ->
        port.delete(id).also { removed -> if (removed) forget(id) }
    }

    /** Where the model [id] comes from, in the app's words; null when that is not known. */
    fun lineFor(id: String): String? = lines.get()[id]

    /** The steps of one download follow each other, so no two of them write at the same time. */
    private fun put(id: String, line: String?) = lines.set(if (line == null) lines.get() - id else lines.get() + (id to line))
}

/** The app's sentence [text] about the model [id], said at the time [since]. Only a busy source names a wait in minutes. */
private class KeptRefusal(val id: String, private val text: String, private val since: Long) {
    private val wait: Int = Regex("""(\d+) minutes?\.$""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    private val busy: SourceReason? = listOf(SourceReason.SERVER_BUSY, SourceReason.GITHUB_BUSY)
        .firstOrNull { wait > 0 && ModelMessages.sourceRefused(it, wait) == text }

    /** The sentence as it reads at [time]: a wait gets shorter, and when it is over there is nothing left to say. */
    fun at(time: Long): String? {
        if (busy == null) return text
        val left = wait * MINUTE_MS - (time - since).coerceAtLeast(0)
        return if (left <= 0) null else ModelMessages.sourceRefused(busy, ((left + MINUTE_MS - 1) / MINUTE_MS).toInt())
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}

/** Gives [view] the readers of the speech models' source lines and refusals; a view that shows no model is left alone. */
internal fun showModelSourceOn(app: BreakerApp, view: Any) {
    val control = view as? DownloadControl ?: return
    control.showModelSource { id -> app.tileHost.modelSources.lineFor(id) }
    control.showModelRefusal { id -> app.tileHost.modelSources.refusalFor(id) }
}

/**
 * The saved server [address] cut to `scheme://host[:port]`, which is all a model request needs: a saved address may
 * carry a path or a slash at its end. Null for a text that names no host, the blank one included.
 */
internal fun originOf(address: String): String? {
    val text = address.trim()
    val scheme = text.substringBefore("://", "")
    val authority = text.substringAfter("://", "").takeWhile { it != '/' && it != '?' && it != '#' }
    return if (scheme.isEmpty() || authority.isEmpty()) null else "$scheme://$authority"
}
