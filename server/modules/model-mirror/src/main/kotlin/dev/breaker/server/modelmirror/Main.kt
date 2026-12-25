package dev.breaker.server.modelmirror

import dev.breaker.server.modelmirror.upstream.AssetDownload
import dev.breaker.server.modelmirror.upstream.JdkUpstreamHttp
import dev.breaker.server.modelmirror.upstream.ReleaseLister
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

private const val FOLDER_VARIABLE = "BREAKER_MODEL_MIRROR_DIR"
private const val DEFAULT_FOLDER = "/var/lib/breaker/models"

// Not covered by unit tests (it needs the network); everything it calls is.
fun main() {
    val folder = try {
        mirrorFolder(System.getenv())
    } catch (failure: IllegalArgumentException) {
        System.err.println(failure.message)
        exitProcess(2)
    }
    val http = JdkUpstreamHttp()
    val mirror = MirrorRun(
        entries = MirrorRun.mirrorSet(),
        store = MirrorStore(folder),
        list = ReleaseLister(http)::assets,
        download = AssetDownload(http)::download,
        check = ArchiveCheck()::check,
    )
    runBlocking { MirrorSchedule.runForever(mirror) }
}

/** The folder of the volume: [FOLDER_VARIABLE], or the place compose mounts it when that is not set or blank. */
internal fun mirrorFolder(environment: Map<String, String>): Path {
    val folder = Path.of(environment[FOLDER_VARIABLE]?.takeIf { it.isNotBlank() } ?: DEFAULT_FOLDER)
    require(folder.isAbsolute) { "model-mirror: $FOLDER_VARIABLE must be an absolute path" }
    return folder
}
