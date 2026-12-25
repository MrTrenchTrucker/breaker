package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.HttpModelFetcher
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.dictation.stt.ondevice.ModelFetcher
import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.shared.models.ModelEntry
import java.io.File

/*
 * The install port of the speech model download: what an install came to, the port, and the real port over
 * the speech module's installer. Split from ModelSupport.kt to keep that file under the line cap.
 */

/** What an install attempt came to. */
sealed class InstallOutcome {
    /** The model is installed, verified and unpacked. */
    object Installed : InstallOutcome()

    /** Nothing was installed because the phone has too little free space. */
    object NoSpace : InstallOutcome()

    /** Nothing usable was installed; [reason] is the installer's fixed sentence and [refusal] its category, when the installer named one. */
    data class Refused(val reason: String, val refusal: ModelInstaller.Refusal? = null) : InstallOutcome()
}

/** Installs one registry model into the local store. Blocking: call it off the main thread. */
interface ModelInstallPort {
    fun install(entry: ModelEntry): InstallOutcome

    /**
     * Installs like [install] and reports the model bytes received so far and the total, on the thread
     * that installs; the total is -1 when the length is not known. The default ignores the reports.
     */
    fun install(entry: ModelEntry, onProgress: (received: Long, total: Long) -> Unit): InstallOutcome = install(entry)

    /**
     * Installs like the form above and says whether the driver allowed a metered network for this one install
     * ([allowMetered]). Only a port whose fetch stops on a metered network needs the answer; the default ignores it.
     */
    fun install(entry: ModelEntry, allowMetered: Boolean, onProgress: (received: Long, total: Long) -> Unit): InstallOutcome =
        install(entry, onProgress)
}

/**
 * An install port that asks [installer] to install and maps its answer. [installerWithProgress] is the
 * same install with the progress callback and is optional: the callback form of [install] uses it when
 * it is given, and otherwise ignores the reports and behaves like the one-argument form. The mapping of
 * the installer's answer is in one place, [toOutcome], for both forms. The optional parameter comes
 * first so that a trailing lambda still binds to [installer].
 */
class InstallerPort(
    private val installerWithProgress: ((ModelEntry, (Long, Long) -> Unit) -> ModelInstaller.InstallResult)? = null,
    private val installer: (ModelEntry) -> ModelInstaller.InstallResult,
) : ModelInstallPort {
    override fun install(entry: ModelEntry): InstallOutcome = toOutcome(installer(entry))

    override fun install(entry: ModelEntry, onProgress: (received: Long, total: Long) -> Unit): InstallOutcome =
        toOutcome(installerWithProgress?.invoke(entry, onProgress) ?: installer(entry))

    private fun toOutcome(result: ModelInstaller.InstallResult): InstallOutcome =
        when (result) {
            is ModelInstaller.InstallResult.Installed -> InstallOutcome.Installed
            is ModelInstaller.InstallResult.Refused ->
                if (result.refusal == ModelInstaller.Refusal.NO_SPACE) {
                    InstallOutcome.NoSpace
                } else {
                    InstallOutcome.Refused(result.detail, result.refusal)
                }
        }
}

/** The real install port over [store], fetching with the module's network fetcher from the server [sources] holds, or from GitHub. */
internal fun modelInstallPortFor(store: LocalModelStore, sources: ModelSources): ModelInstallPort =
    modelInstallPortFor(store, HttpModelFetcher(sources.endpoint))

/**
 * The real install port over [store]: the speech engine module's installer, fetching through [fetcher].
 * It reports the fetch progress too.
 * [usableSpace] is the installer's free-space reader; the default asks the file system, and a test may
 * hand in another so that the result does not depend on the disk of the machine it runs on.
 */
fun modelInstallPortFor(
    store: LocalModelStore,
    fetcher: ModelFetcher,
    usableSpace: (File) -> Long = { it.usableSpace },
): ModelInstallPort {
    val modelInstaller = ModelInstaller(store, fetcher, usableSpace = usableSpace)
    return InstallerPort(
        installerWithProgress = { entry, progress -> modelInstaller.install(entry, progress) },
        installer = { modelInstaller.install(it) },
    )
}
