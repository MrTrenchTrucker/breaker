package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import javax.crypto.spec.SecretKeySpec

/**
 * The real root with the real account-change guard over [folder], and a list that stands for the sync queue. The
 * website sign-in of [signInAsSeven] always comes back as account 7; [seedSession] stores the session before it.
 */
internal class SignOutQueueRig(private val folder: File) {
    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address: String = "https://example.test"
    private val exchangeHttp =
        HrHttp { AuthHttpReply(200, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray()) }

    val queue: MutableList<String> = arrayListOf("take-a", "delete-b")
    val markers: ClearMarkers = ClearMarkers(folder)
    val ownerFile: LocalOwnerFile = LocalOwnerFile(File(folder, LocalOwnerFile.FILE_NAME))

    /** Whether the drain's session gate gave a session while the guard cleared the queue; null when it cleared nothing. */
    var gateOpenAtClear: Boolean? = null
        private set

    private val guard: LocalAccountChangeGuard by lazy {
        LocalAccountChangeGuard(
            ownerFile = ownerFile,
            markerFile = markers.signInMarkerFile,
            clearQueue = {
                gateOpenAtClear = gateIsOpen()
                queue.clear()
            },
            clearCursor = { },
            clearRows = { },
            clearTombstones = { },
            clearTraining = { },
        )
    }

    val root: BreakerCompositionRoot by lazy {
        val built = BreakerCompositionRoot(
            filesDir = folder,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(hrLoginHttp(), 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> exchangeHttp },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        ).also { it.accountChangeGuard = { guard } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        built
    }

    /** True when a drain that starts at this moment gets a session. */
    fun gateIsOpen(): Boolean {
        val gate = markers.sessionGate { root.addressedSession()?.session }
        return gate() != null
    }

    /** Stores a session record of account [accountId], or a record without an account id when it is null. */
    fun seedSession(accountId: Long?) {
        val named: String = if (accountId == null) "" else ",\"account_id\":$accountId"
        val record: String = "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$address\"$named}"
        FileSessionVault(authSessionFile(folder), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(record)
    }

    /** Signs out through the launcher's own action with the queue step the application class names. */
    fun signOut() {
        val background = ManualBackground()
        val main = ManualMain()
        val step: SignOutQueue = signOutQueue(folder, root.previousIdentity) { queue.clear() }
        signOutAction(
            authService = root.authService,
            sessionLive = root.sessionLive,
            clearAll = { signOutClear(markers, { step.clearWhenUnowned() }, { }, { }, { }) },
            refresh = { },
            pushForSignout = { },
            beforeLogout = { step.recordOwner() },
            background = background,
            main = main,
        )()
        background.runAll()
        main.drain()
    }

    /** Takes a website return for account 7; answers whether the return is handled. */
    fun signInAsSeven(): Boolean {
        root.signInHolder.begin()
        return root.handoffReturnFlow.handle("android.intent.action.VIEW", "breaker://handoff?code=$HR_CODE")
    }
}
