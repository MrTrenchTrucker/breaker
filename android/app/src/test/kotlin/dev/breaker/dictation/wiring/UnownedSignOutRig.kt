package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** Stands for the end of the process: nothing in the app catches it. */
internal class ProcessGone : Error("the process ends here")

/**
 * A phone that holds the data of one person, over the files in [folder]: history rows, a waiting take and a voice
 * recording. The root, the guard, the session side, the sign-out action and the start-up finish are the real ones, put
 * together as the application class does it. The data and the files outlive the process, so [restart] is a new process
 * over the same phone.
 */
internal class UnownedSignOutRig(private val folder: File) {
    private val address = "https://example.test"
    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")

    private val ownerTemp = File(folder, LocalOwnerFile.FILE_NAME + ".tmp")
    private val recording = File(folder, "$TRAINING_FOLDER/1/wake/a.wav")

    val ownerFile = LocalOwnerFile(File(folder, LocalOwnerFile.FILE_NAME))
    val markers = ClearMarkers(folder)
    val mark = File(folder, "unowned-data")
    val rows: MutableList<String> = mutableListOf()
    val takes: MutableList<String> = mutableListOf()

    /** The clear steps in the order they ran. */
    val steps: MutableList<String> = mutableListOf()

    /** Thrown by the clear of the queue while it is set. */
    var queueFailure: Throwable? = null

    /** Runs when the logout is asked for, before the stored record goes. */
    var atLogout: () -> Unit = { }

    /** Runs right after the marker of the sign-out clear is set. */
    var afterSignOutMarker: () -> Unit = { }

    private val queue = object : PhoneQueue {
        override fun requeueKeyConflicts(): Int = 0
        override fun waitingTakes(): Int = takes.size
        override fun conflictTakes(): Int = 0
        override fun clearAll() {
            steps += "queue"
            queueFailure?.let { throw it }
            takes.clear()
        }
    }

    var phone: Phone = Phone()
        private set

    fun restart() {
        phone = Phone()
    }

    fun seedData() {
        rows += listOf("note-a", "note-b")
        takes += "take-a"
        recording.parentFile.mkdirs()
        recording.writeText("x")
    }

    fun seedKeys() = credentialVaultWiring(folder) { softwareKey }
        .saveKeys(AccountKeys(DataEncryptionKey(hrDekBytes()), BoxPrivateKey(hrBoxBytes())), 3)

    /** Stores the session record of [accountId], or a record that names no account when it is null. */
    fun seedRecord(accountId: Long?) {
        val named = if (accountId == null) "" else ",\"account_id\":$accountId"
        FileSessionVault(authSessionFile(folder), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(
            "{\"user_id\":\"u-1\",\"username\":\"ada\",\"token\":\"tok\",\"role\":\"user\"," +
                "\"scopes\":[\"transcribe\"],\"server\":\"$address\"$named}",
        )
    }

    /** Puts bytes that no key opens where the session file is; the first one is the version byte of a sealed file. */
    fun seedUnreadableRecord() = authSessionFile(folder).writeBytes(ByteArray(64) { (it * 7 + 1).toByte() })

    /** Puts a folder that is not empty in the place of [file], so nothing can be written there. */
    private fun block(file: File) = assertTrue(File(file, "in-the-way").mkdirs())

    private fun free(file: File) = assertTrue(file.renameTo(File(folder, "moved-" + file.name)))

    /** Puts a folder where the mark goes, so the mark cannot be written. */
    fun blockTheMark() = block(mark)

    fun freeTheMark() = free(mark)

    /** The same for the marker of the sign-in clear. */
    fun blockTheMarker() = block(markers.signInMarkerFile)

    fun freeTheMarker() = free(markers.signInMarkerFile)

    /** Puts a folder where the owner is written first, so no owner can be recorded; the owner reads as before. */
    fun blockTheOwner() = block(ownerTemp)

    fun freeTheOwner() = free(ownerTemp)

    /** Puts a folder where the keys file is: a sign-in runs its clear and then cannot store its keys. */
    fun blockTheSignIn() = block(credentialsFile(folder))

    fun freeTheSignIn() = free(credentialsFile(folder))

    fun assertHistoryAndRecordingsGone(by: String) {
        assertEquals("app: $by: the history of the person before", emptyList<String>(), rows)
        assertFalse("app: $by: the voice recordings of the person before", recording.exists())
    }

    fun assertNothingLeft(by: String) {
        assertHistoryAndRecordingsGone(by)
        assertEquals("app: $by: the takes of the person before", emptyList<String>(), takes)
    }

    fun assertAllThere(by: String) {
        assertEquals("app: $by: the history", listOf("note-a", "note-b"), rows)
        assertEquals("app: $by: the takes", listOf("take-a"), takes)
        assertTrue("app: $by: the voice recordings", recording.isFile)
    }

    inner class Phone {
        private val background = ManualBackground()
        private val main = ManualMain()
        private var exchange: ByteArray = ByteArray(0)

        val root: BreakerCompositionRoot = BreakerCompositionRoot(
            filesDir = folder,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(hrLoginHttp(), 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> HrHttp { AuthHttpReply(200, exchange) } },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        )
        private val guard: LocalAccountChangeGuard = localAccountChangeGuard(
            folder,
            markers,
            clearQueue = { queue.clearAll() },
            clearCursor = { steps += "cursor" },
            clearRows = {
                steps += "rows"
                rows.clear()
            },
            clearTombstones = { steps += "tombstones" },
            clearTraining = {
                steps += "training"
                clearTrainingData(folder)
            },
            clearKept = { steps += "kept" },
        )
        val sync: SessionSync = SessionSync(root, folder, markers, queue, true, main)

        init {
            root.accountChangeGuard = { guard }
            root.settingsStore.save(AppSettings().copy(serverUrl = address))
        }

        /** Signs out through the launcher's own action, with the steps the application class names. */
        fun signOut() {
            val service: AuthService = root.authService
            signOutAction(
                authService = object : AuthService by service {
                    override fun logout() {
                        atLogout()
                        service.logout()
                    }
                },
                sessionLive = root.sessionLive,
                clearAll = {
                    signOutClear(
                        markers,
                        {
                            afterSignOutMarker()
                            sync.signOutStep.clearWhenUnowned()
                        },
                        { },
                        { },
                        { removeInstalledModel(folder) },
                    )
                },
                refresh = { },
                pushForSignout = { },
                beforeLogout = { sync.signOutStep.recordOwner() },
                background = background,
                main = main,
            )()
            background.runAll()
            main.drain()
        }

        /** A website sign-in of [account]. */
        fun signIn(account: Long): SignInReturnState? {
            exchange = hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 })
                .replace("\"account_id\":7", "\"account_id\":$account").toByteArray()
            root.signInHolder.begin()
            root.handoffReturnFlow.handle("android.intent.action.VIEW", "breaker://handoff?code=$HR_CODE")
            return root.signInReturnStore.take()
        }

        /** The start-up finish, with the steps the application class names. */
        fun startUp() {
            finishStartUpClears(
                markers = markers,
                filesDir = folder,
                previousIdentity = root.previousIdentity,
                clearQueue = { queue.clearAll() },
                clearCursor = { steps += "cursor" },
                clearRows = {
                    steps += "rows"
                    rows.clear()
                },
                clearTombstones = { steps += "tombstones" },
                clearTraining = {
                    steps += "training"
                    clearTrainingData(folder)
                },
                clearInstalledModel = { removeInstalledModel(folder) },
                endSession = { sync.endOnThisPhone() },
                endSessionWithoutKeys = { sync.endWithoutKeys() },
            )
            main.drain()
        }
    }
}
