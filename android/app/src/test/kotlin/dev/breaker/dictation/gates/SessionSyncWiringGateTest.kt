package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lines that join the sync queue, the session and Home and that no JVM test can run, because they stand in the
 * application class, in the launcher's Home entry, in the change-password mount and in the adapter over the queue
 * service. Each rule reads the real
 * source with comments and literal text removed, and each edited sample must break its rule. `SyncReleaseGateWiringTest`
 * holds the pull and the pending fetch.
 */
internal class SessionSyncWiringGateTest {
    private val app = "kotlin/dev/breaker/dictation/BreakerApp.kt"
    private val entry = "kotlin/dev/breaker/dictation/host/LauncherEntry.kt"
    private val adapter = "kotlin/dev/breaker/dictation/wiring/SessionSync.kt"
    private val waiting = "kotlin/dev/breaker/dictation/wiring/SealedSyncWiring.kt"
    private val change = "kotlin/dev/breaker/dictation/wiring/ChangePasswordHostWiring.kt"

    /** [text] must stand in the code of [file] once, blanks aside; each of [breaks] put in its place must break that. */
    private class Rule(val name: String, val file: String, val text: String, vararg val breaks: String)

    private val rules: List<Rule> = listOf(
        Rule("THE_SESSION_SIDE_READS_THE_APP_PARTS", app,
            "SessionSync(compositionRoot, filesDir, clearMarkers, ServicePhoneQueue { syncService }, syncOn,",
            "SessionSync(compositionRoot, filesDir, clearMarkers, ServicePhoneQueue { syncService }, true,"),
        Rule("THE_QUEUE_SERVICE_OPENS_THE_RUN", app, "runScope = sessionSync.syncRun,", "", "runScope = null,"),
        Rule("THE_UPLOADER_TAKES_THE_SESSION_OF_THE_RUN", app,
            "syncUploader: SyncUploader by lazy { sessionSync.uploader(JdkHttpTransport(compositionRoot.serverUrl)) }",
            "syncUploader: SyncUploader by lazy { SyncHttpUploader(JdkHttpTransport(compositionRoot.serverUrl), limits, compositionRoot.addressedSession) }"),
        Rule("THE_OLDER_READ_TELLS_A_REFUSED_SESSION", app,
            "olderRowsTransport(syncOn, compositionRoot.serverUrl, compositionRoot.addressedSession, syncService, onRefused = sessionSync.onRefused,",
            "olderRowsTransport(syncOn, compositionRoot.serverUrl, compositionRoot.addressedSession, syncService,"),
        Rule("A_PARKED_ROW_DRAWS_HOME", app,
            "attention = sessionSync.attention, redrawHome = sessionSync::redrawHome)",
            "attention = sessionSync.attention)"),
        Rule("A_SIGN_IN_SENDS_THE_TAKES_UNDER_SYNC_ON", app,
            "if (syncOn) sessionSync.sendAfterSignIn { syncWorker }",
            "", "sessionSync.sendAfterSignIn { syncWorker }"),
        Rule("A_DONE_PASSWORD_CHANGE_RUNS_THE_STEP_OF_A_SIGN_IN", change,
            "ChangePasswordSubmitHandler(changer, root.rekey.finish, MainLooperPost(), OneShotBackground(), changeInFlight, root.rekey::signedIn) {",
            "ChangePasswordSubmitHandler(changer, root.rekey.finish, MainLooperPost(), OneShotBackground(), changeInFlight) {",
            "ChangePasswordSubmitHandler(changer, root.rekey.finish, MainLooperPost(), OneShotBackground(), changeInFlight, { }) {"),
        Rule("THE_SIGN_OUT_KEEPS_THE_QUEUE_OF_AN_OWNER", app,
            "signOutClear(clearMarkers, { sessionSync.signOutStep.clearWhenUnowned() },",
            "signOutClear(clearMarkers, { syncService.clearAll() },", "signOutClear(clearMarkers, { },"),
        Rule("THE_START_UP_FINISH_GETS_THE_REAL_CLEAR", app,
            "clearQueue = { syncService.clearAll() },",
            "clearQueue = { sessionSync.signOutStep.clearWhenUnowned() },", "clearQueue = { },"),
        Rule("THE_START_UP_FINISH_ENDS_THE_SESSION", app,
            "clearInstalledModel = { removeInstalledModel(filesDir) },\n                    endSession = { sessionSync.endOnThisPhone() },",
            "clearInstalledModel = { removeInstalledModel(filesDir) },",
            "clearInstalledModel = { removeInstalledModel(filesDir) },\n                    endSession = { },"),
        Rule("THE_START_UP_FINISH_ENDS_A_SESSION_WITHOUT_KEYS", app,
            "endSessionWithoutKeys = { sessionSync.endWithoutKeys() },", "", "endSessionWithoutKeys = { },"),
        Rule("ANOTHER_ACCOUNT_GETS_THE_REAL_CLEAR", app,
            "localAccountChangeGuard(filesDir, clearMarkers, { syncService.clearAll() },",
            "localAccountChangeGuard(filesDir, clearMarkers, { sessionSync.signOutStep.clearWhenUnowned() },"),
        Rule("ANOTHER_ACCOUNT_DROPS_THE_KEPT_RECORDING", app,
            "clearKept = { compositionRoot.dictation.runner.accountChanged() }, clearTraining = {",
            "clearTraining = {", "clearKept = { }, clearTraining = {",
            "clearKept = { compositionRoot.dictation.runner.clearKept() }, clearTraining = {"),
        Rule("EVERY_SIGN_IN_NAMES_ITS_SERVER_TO_THE_KEPT_RECORDING", app,
            "onSignIn = { compositionRoot.dictation.runner.kept?.signInAt(compositionRoot.serverUrl()) },",
            "", "onSignIn = { },"),
        Rule("THE_SIGN_OUT_NAMES_THE_OWNER_BEFORE_THE_LOGOUT", entry,
            "beforeLogout = { app.sessionSync.signOutStep.recordOwner() },", "beforeLogout = { },"),
        Rule("HOME_COUNTS_THE_WAITING_TAKES", entry,
            "waitingTakes = { app.sessionSync.waitingTakes() },",
            "waitingTakes = { 0 },", "waitingTakes = { app.sessionSync.refusedTakes() },"),
        Rule("HOME_COUNTS_THE_REFUSED_TAKES", entry,
            "refusedTakes = { app.sessionSync.refusedTakes() },",
            "refusedTakes = { 0 },", "refusedTakes = { app.sessionSync.waitingTakes() },"),
        Rule("HOME_KNOWS_THE_KEPT_RECORDING", entry,
            "recordingKept = { app.compositionRoot.dictation.runner.keptState() == KeptState.KEPT },",
            "recordingKept = { false },"),
        Rule("EACH_HOME_IS_THE_ONE_DRAWN_AGAIN", entry,
            ").also { home -> app.sessionSync.showHome(home) { shown -> (shown as? dev.breaker.dictation.ui.HomeControl)?.refresh() } }",
            ")", ").also { home -> app.sessionSync.showHome(home) { (home as? dev.breaker.dictation.ui.HomeControl)?.refresh() } }"),
        Rule("EACH_SETTINGS_IS_DRAWN_WHEN_THE_SESSION_ENDS", entry,
            ".also { view -> app.sessionSync.showSettings(view) { shown -> (shown as? dev.breaker.dictation.ui.DownloadControl)?.refresh() } }",
            "", ".also { view -> app.sessionSync.showSettings(view) { (view as? dev.breaker.dictation.ui.DownloadControl)?.refresh() } }"),
        Rule("THE_SIGN_IN_BLOCK_IS_DRAWN_WHEN_THE_SESSION_ENDS", entry,
            "app.sessionSync.showSignIn(signInView) { shown -> (shown as? dev.breaker.dictation.ui.SignInStartControl)?.refresh() }",
            "", "app.sessionSync.showSignIn(signInView) { (signInView as? dev.breaker.dictation.ui.SignInStartControl)?.refresh() }"),
        Rule("THE_ADAPTER_PUTS_CONFLICTS_BACK", adapter,
            "requeueKeyConflicts(): Int = service().requeueKeyConflicts()", "requeueKeyConflicts(): Int = 0"),
        Rule("THE_ADAPTER_COUNTS_WAITING_TAKES", adapter,
            "waitingTakes(): Int = service().waitingTakes()", "waitingTakes(): Int = service().conflictTakes()"),
        Rule("THE_ADAPTER_COUNTS_CONFLICTS", adapter,
            "conflictTakes(): Int = service().conflictTakes()", "conflictTakes(): Int = service().parkedCount()"),
        Rule("THE_ADAPTER_CLEARS_THE_QUEUE", adapter, "service().clearAll()", "Unit"),
        Rule("THE_ADAPTER_CLEARS_QUEUE_AND_CURSOR_FOR_ANOTHER", adapter,
            "clearForAnother() { clearAll(); service().clearPullCursor() }",
            "clearForAnother() { clearAll() }", "clearForAnother() { service().clearPullCursor() }"),
        Rule("THE_WAITING_STEP_READS_THE_SESSION_OF_THE_ROOT", waiting,
            "convertWaitingCopiesWith({ credentialVault }, serverUrl, addressedSession) {",
            "convertWaitingCopiesWith({ credentialVault }, serverUrl, syncRun::session) {"),
        Rule("THE_WAITING_STEP_HANDS_ITS_OWN_UPLOADER_ON", waiting,
            "sync.convertWaitingCopies(pending, keys, uploader)",
            "sync.convertWaitingCopies(pending, keys)", "sync.convertWaitingCopies(pending, keys, syncUploader)"),
        Rule("THE_REKEY_FINISH_READS_THE_SESSION_OF_THE_ROOT", waiting,
            "resealPass(root.addressedSession, root.credentialVault, root.serverUrl, transport, isQueued)",
            "resealPass(syncRun::session, root.credentialVault, root.serverUrl, transport, isQueued)"),
    )

    private fun codeOf(source: String): String = AppSourceFiles.strip(source).code.filterNot { it.isWhitespace() }

    private fun timesIn(source: String, rule: Rule): Int =
        codeOf(source).split(rule.text.filterNot { it.isWhitespace() }).size - 1

    @Test
    fun `every joint stands in the real source once`() {
        for (rule in rules) {
            assertEquals("app: ${rule.file} breaks ${rule.name}", 1, timesIn(AppSourceFiles.mainFile(rule.file), rule))
        }
    }

    @Test
    fun `every edited sample breaks its rule`() {
        for (rule in rules) {
            val source = AppSourceFiles.mainFile(rule.file)
            assertTrue("app: the sample of ${rule.name} lost its text", source.contains(rule.text))
            for (change in rule.breaks) {
                assertFalse("app: ${rule.name} holds on '$change'", timesIn(source.replace(rule.text, change), rule) == 1)
            }
        }
    }

    @Test
    fun `a joint in a comment does not count`() {
        val rule = rules.single { it.name == "A_PARKED_ROW_DRAWS_HOME" }
        assertEquals(0, timesIn("// ${rule.text}\nclass A\n", rule))
    }
}
