package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the change-password joints that no JVM behaviour test reaches, because they live in the Android application
 * sources: the activity mounts the host and passes its open to the settings rebuild; the host builds the view with the
 * submit handler, keeps the view as the handler's control and shows it; the mount hands the root's rekey finish to the
 * submit handler; the launcher keeps the settings factory call with its argument names. Each pin is counted in the
 * code of its file, with comments and literal text blanked. Each control removes the pinned text from a copy of the
 * source and requires the pin to find nothing in that copy.
 */
internal class ChangePasswordJointsSourceGateTest {

    private val activityCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")).code
    private val hostCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/ChangePasswordHostWiring.kt")).code
    private val launcherCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/host/LauncherEntry.kt")).code

    private val mountPin: String =
        "val changePassword = mountChangePasswordHost(this, app.compositionRoot, ::openSettings, ::closeSettings)"
    private val argumentPin: String =
        "onChangePassword = changePassword?.let { host -> { host.open() } }"
    private val viewPin: String = "createChangePasswordView(activity, settings, handler::submit)"
    private val controlPin: String = "handler.control = view as ChangePasswordControl"
    private val showPin: String = "activity.setContentView(view)"
    private val handlerPin: String = "ChangePasswordSubmitHandler(changer, root.rekey.finish,"
    private val guardPin: String = "\nprivate val changeInFlight = ChangeInFlight()\n"
    private val guardUsePin: String = "OneShotBackground(), changeInFlight"

    /** The settings factory call, line by line, as it stands before the change-password slice (trimmed). */
    private val settingsCallBlock: List<String> = listOf(
        "createSettingsView(",
        "activity,",
        "refreshing,",
        "modelReady = { modelReady.isReady() },",
        "downloadLine = downloadLine,",
        "onThemeChanged = dev.breaker.dictation.wiring.repaintOnThemeChange(activity, app.settingsStore),",
        "onDownloadModel = { app.tileHost.requestDownload() },",
        "sessionLive = { app.compositionRoot.sessionLive.liveNow() },",
        "onSignIn = onSignIn,",
        "serverAddressStatus = { app.compositionRoot.serverAddressStatus() },",
        "offeredModels = { offeredSpeechModels() },",
        "installedModel = { id -> modelReady.isReadyFor(id) },",
        "downloadingModelId = { app.tileHost.downloadingModelId() },",
        "onDownloadModelId = { id -> app.tileHost.requestDownload(id, selectOnDoneUnlessInUseReady(modelSelectWriterFor(app.settingsStore, app.compositionRoot.modelStore), modelReady::isReady, app.sessionSync::redrawHome)) },",
        "onDeleteModel = { id -> app.tileHost.deleteModel(id) },",
        "onUseModel = { id -> app.tileHost.useModel(id) },",
        "trainingRow = { dev.breaker.dictation.wiring.trainingRowFor(app) },",
        "onOpenTraining = onOpenTraining,",
    )

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    /** How many times the trimmed lines of [block] follow each other, in order, in the trimmed lines of [code]. */
    private fun blockCount(code: String, block: List<String>): Int {
        val lines: List<String> = code.lines().map { it.trim() }
        var count = 0
        for (start in 0..lines.size - block.size) {
            if (lines.subList(start, start + block.size) == block) {
                count += 1
            }
        }
        return count
    }

    @Test
    fun `app the activity mounts the change-password host exactly once`() {
        assertEquals(
            "app: the mount line must appear exactly once in the activity",
            1,
            occurrences(activityCode, mountPin),
        )
    }

    @Test
    fun `app the activity passes the change-password open to the settings rebuild exactly once`() {
        assertEquals(
            "app: the activity must pass onChangePassword to the settings rebuild exactly once",
            1,
            occurrences(activityCode, argumentPin),
        )
    }

    @Test
    fun `app the host builds the change-password view with the submit handler exactly once`() {
        assertEquals(
            "app: the host must build the view with the handler's submit exactly once",
            1,
            occurrences(hostCode, viewPin),
        )
    }

    @Test
    fun `app the host keeps the view as the handler's control exactly once`() {
        assertEquals(
            "app: the host must keep the view as the handler's control exactly once",
            1,
            occurrences(hostCode, controlPin),
        )
    }

    @Test
    fun `app the host shows the change-password view exactly once`() {
        assertEquals(
            "app: the host must show the view exactly once",
            1,
            occurrences(hostCode, showPin),
        )
    }

    @Test
    fun `app the mount hands the root's rekey finish to the submit handler exactly once`() {
        assertEquals(
            "app: the mount must hand the root's rekey finish to the submit handler exactly once",
            1,
            occurrences(hostCode, handlerPin),
        )
    }

    @Test
    fun `app the mount hands every handler the one guard of the process`() {
        assertEquals("app: the guard must stand once at the top level", 1, occurrences(hostCode, guardPin))
        assertEquals("app: the mount must hand on that guard once", 1, occurrences(hostCode, guardUsePin))
    }

    @Test
    fun `app the launcher keeps the settings factory call with its argument names exactly once`() {
        assertEquals(
            "app: the launcher must keep the settings factory call with the same argument names exactly once",
            1,
            blockCount(launcherCode, settingsCallBlock),
        )
    }

    @Test
    fun `app a copy of the activity without the mount line reports the pin missing`() {
        val mutant = activityCode.replace(mountPin, "")
        assertEquals(
            "app: the copy without the mount line must report the pin missing",
            0,
            occurrences(mutant, mountPin),
        )
    }

    @Test
    fun `app a copy of the activity without the callback argument reports the pin missing`() {
        val mutant = activityCode.replace(argumentPin, "")
        assertEquals(
            "app: the copy without the callback argument must report the pin missing",
            0,
            occurrences(mutant, argumentPin),
        )
    }

    @Test
    fun `app a copy of the host without the view call reports the pin missing`() {
        val mutant = hostCode.replace(viewPin, "")
        assertEquals(
            "app: the copy without the view call must report the pin missing",
            0,
            occurrences(mutant, viewPin),
        )
    }

    @Test
    fun `app a copy of the host without the control hand-off reports the pin missing`() {
        val mutant = hostCode.replace(controlPin, "")
        assertEquals(
            "app: the copy without the control hand-off must report the pin missing",
            0,
            occurrences(mutant, controlPin),
        )
    }

    @Test
    fun `app a copy of the host without the show call reports the pin missing`() {
        val mutant = hostCode.replace(showPin, "")
        assertEquals(
            "app: the copy without the show call must report the pin missing",
            0,
            occurrences(mutant, showPin),
        )
    }

    @Test
    fun `app a copy of the host without the rekey finish hand-off reports the pin missing`() {
        val mutant = hostCode.replace(handlerPin, "")
        assertEquals(
            "app: the copy without the rekey finish hand-off must report the pin missing",
            0,
            occurrences(mutant, handlerPin),
        )
    }

    @Test
    fun `app a copy of the launcher without the last argument reports the block missing`() {
        val mutant = launcherCode.lines().filterNot { it.trim() == "onOpenTraining = onOpenTraining," }.joinToString("\n")
        assertEquals(
            "app: the copy without the last settings argument must report the block missing",
            0,
            blockCount(mutant, settingsCallBlock),
        )
    }
}
