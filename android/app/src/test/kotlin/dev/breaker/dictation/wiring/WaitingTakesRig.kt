package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.core.port.SyncService
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.sync.PermanentRefusalException
import dev.breaker.dictation.sync.SyncRunScope
import dev.breaker.dictation.sync.SyncUploader
import dev.breaker.dictation.sync.UploadOutcome
import dev.breaker.dictation.ui.ChangePasswordControl
import dev.breaker.shared.api.SyncPush
import java.io.File
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

/** One take the server took: its id, the key version it is sealed at and the account of the token it came with. */
internal data class StoredTake(val id: String, val keyVersion: Int, val account: Long)

/** The sync route of a server: 401 for a token it does not know, 409 for another key version, else the take is stored. */
internal class TakeServer : HttpTransport {
    /** The account of each token the server accepts. */
    val accounts: MutableMap<String, Long> = mutableMapOf()
    var keyVersion: Int = 1
    val stored: MutableList<StoredTake> = mutableListOf()
    val statuses: MutableList<Int> = mutableListOf()

    /** Runs once, after the next answer is decided and before it is given. */
    var duringNextCall: (() -> Unit)? = null

    override fun send(request: CallRequest): BytesReply {
        val token = request.headers.first { it.first == "Authorization" }.second.removePrefix("Bearer ")
        val body = String(checkNotNull(request.body), Charsets.UTF_8)
        val version = field(body, "\"key_version\":([0-9]+)").toInt()
        val account = accounts[token]
        val status = when {
            account == null -> 401
            version != keyVersion -> 409
            else -> 204
        }
        if (account != null && status == 204) stored += StoredTake(field(body, "\"client_id\":\"([^\"]+)\""), version, account)
        statuses += status
        val hook = duringNextCall
        duringNextCall = null
        hook?.invoke()
        return BytesReply(status, ByteArray(0))
    }

    override fun open(request: CallRequest): StreamReply = throw UnsupportedOperationException("not used")

    private fun field(body: String, pattern: String): String = checkNotNull(Regex(pattern).find(body)).groupValues[1]
}

/** One row of the stand-in queue; [refusedAt] is the key version of a 409, or null for a row that can be sent. */
internal class TakeRow(val id: String, val text: String, var refusedAt: Int? = null)

/**
 * A stand-in for the queue service, whose constructor the app module cannot reach. It follows the rules the sync module
 * proves: a run opens and closes the scope, a row is sealed before the uploader is asked, a 409 parks it at its version,
 * it goes back only at a higher one. Unlike the real drain this one puts no row back, so the sign-in step is seen alone.
 */
internal class QueueStandIn(
    private val rows: MutableList<TakeRow>,
    private val keys: () -> RecordKeys,
    private val uploader: () -> SyncUploader,
    private val scope: () -> SyncRunScope,
) : SyncService, PhoneQueue {
    override fun pushPending(): SyncReport {
        scope().begin()
        try {
            var pushed = 0
            var parked = 0
            for (row in rows.filter { it.refusedAt == null }) {
                val sealed = keys().seal(row.id, row.text.toByteArray()) ?: return SyncReport(pushed, 0, parked)
                val outcome = try {
                    uploader().upload(SyncPush(row.id, sealed.keyVersion, sealed.encrypted, null))
                } catch (refusal: PermanentRefusalException) {
                    row.refusedAt = sealed.keyVersion
                    parked += 1
                    continue
                }
                if (outcome != UploadOutcome.CONFIRMED) return SyncReport(pushed, 1, parked)
                rows.remove(row)
                pushed += 1
            }
            return SyncReport(pushed, 0, parked)
        } finally {
            scope().end()
        }
    }

    override fun enqueue(transcription: Transcription): Unit = throw UnsupportedOperationException("not used")

    override fun enqueueDelete(clientId: String): Unit = throw UnsupportedOperationException("not used")

    override fun requeueKeyConflicts(): Int {
        val version = keys().currentKeyVersion()
        val back = rows.filter { row -> row.refusedAt.let { it != null && it < version } }
        back.forEach { it.refusedAt = null }
        return back.size
    }

    override fun waitingTakes(): Int = rows.size

    override fun conflictTakes(): Int = rows.count { it.refusedAt != null }

    override fun clearAll() = rows.clear()

    /** The rows a drain would send. */
    fun liveCount(): Int = rows.count { it.refusedAt == null }
}

/** The change-password screen: notes each answer in [answers]. */
internal class ChangeScreen(private val answers: MutableList<String>) : ChangePasswordControl {
    override fun refresh() {
        answers += "refresh"
    }

    override fun busy() {
        answers += "busy"
    }

    override fun held() {
        answers += "held"
    }

    override fun done() {
        answers += "done"
    }

    override fun failed(line: String?) {
        answers += "failed"
    }

    override fun wrongCurrent() {
        answers += "wrong current"
    }

    override fun signInAgain() {
        answers += "sign in again"
    }
}

/**
 * A phone over the files in [folder]: the real root, account-change guard, markers, session side, uploader, worker,
 * website return and sign-out action, put together as the application class does it. The server, the queue rows and
 * the files outlive the process, so [restart] is a new process over the same phone.
 */
internal class WaitingTakesRig(private val folder: File) {
    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private var exchange: ByteArray = ByteArray(0)
    val server: TakeServer = TakeServer()
    val rows: MutableList<TakeRow> = mutableListOf()
    val ownerFile: LocalOwnerFile = LocalOwnerFile(File(folder, LocalOwnerFile.FILE_NAME))

    /** The status of the answer to a password change; 200 raises the key version of the account by one. */
    var changeStatus: Int = 200

    /** Runs after the server decided about a password change and before its answer reaches the phone. */
    var duringChange: () -> Unit = {}

    private val signInHttp: AuthHttp = keysSettlingHttp(hrLoginHttp(), 3).let { inner ->
        AuthHttp { request: AuthHttpRequest ->
            if (request.url.contains("/v1/auth/change-password")) answerChange() else inner.send(request)
        }
    }
    var phone: Phone = Phone()
        private set

    fun restart() {
        phone = Phone()
    }

    private fun answerChange(): AuthHttpReply {
        if (changeStatus == 200) server.keyVersion += 1
        val version = server.keyVersion
        duringChange()
        return AuthHttpReply(changeStatus, """{"key_version":$version}""".toByteArray())
    }

    inner class Phone {
        private val background = ManualBackground()
        private val main = ManualMain()
        private val home = Any()
        val markers: ClearMarkers = ClearMarkers(folder)
        var redraws: Int = 0
            private set

        val root: BreakerCompositionRoot = BreakerCompositionRoot(
            filesDir = folder,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> signInHttp },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> HrHttp { AuthHttpReply(200, exchange) } },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        )
        private val queue: QueueStandIn =
            QueueStandIn(rows, { recordKeysPort(root.credentialVault) }, { uploader }, { sync.syncRun })
        val sync: SessionSync by lazy { SessionSync(root, folder, markers, queue, true, main) }
        private val uploader: SyncUploader by lazy { sync.uploader(server) }
        val worker: SyncWorker = buildSyncWorker(
            queue,
            background,
            FakeSyncScheduler(),
            markers.sessionGate { root.addressedSession()?.session },
            pendingCount = { queue.liveCount() },
            attention = sync.attention,
            redrawHome = sync::redrawHome,
        )
        private val guard: LocalAccountChangeGuard =
            localAccountChangeGuard(folder, markers, { queue.clearAll() }, { }, { }, { }, { }, { root.dictation.runner.accountChanged() }, { root.dictation.runner.kept?.signInAt(root.serverUrl()) })

        init {
            root.accountChangeGuard = { guard }
            root.settingsStore.save(AppSettings().copy(serverUrl = "https://example.test"))
            sync.showHome(home) { redraws += 1 }
            sync.sendAfterSignIn { worker }
        }

        /** Runs what waits for the background and for the main thread. */
        fun settle() {
            repeat(4) {
                background.runAll()
                main.drain()
            }
        }

        /** A website sign-in of [account] with [token] and keys of [keyVersion]; the server accepts the token from then on. */
        fun signIn(account: Long, token: String, keyVersion: Int): SignInReturnState? {
            server.accounts[token] = account
            exchange = hrExchangeJson(token, keyVersion, ByteArray(40) { 9 })
                .replace("\"account_id\":7", "\"account_id\":$account").toByteArray()
            root.signInHolder.begin()
            root.handoffReturnFlow.handle("android.intent.action.VIEW", "breaker://handoff?code=$HR_CODE")
            return root.signInReturnStore.take()
        }

        /** Saves take [number] and starts a drain, as the save path does; answers its id. */
        fun take(number: Long): String {
            val id = UUID(0L, number).toString()
            rows += TakeRow(id, "take $number")
            worker.onSave()
            return id
        }

        /** Submits a password change with the parts the mount hands to the handler; answers the list the screen notes in. */
        fun changePassword(finish: () -> Unit = root.rekey.finish): List<String> {
            val answers = mutableListOf<String>()
            val changer = checkNotNull(changerOf(root.authService))
            val handler = ChangePasswordSubmitHandler(changer, finish, main, background, ChangeInFlight(), root.rekey::signedIn) { 0 }
            handler.control = ChangeScreen(answers)
            handler.submit("pw".toCharArray(), "new-password".toCharArray())
            return answers
        }

        /** Signs out through the launcher's own action. With [killedAfterMarker] the process ends right after the marker is set. */
        fun signOut(killedAfterMarker: Boolean = false) {
            signOutAction(
                authService = root.authService,
                sessionLive = root.sessionLive,
                clearAll = {
                    if (killedAfterMarker) {
                        markers.setSignOutClearMarker()
                    } else {
                        signOutClear(markers, { sync.signOutStep.clearWhenUnowned() }, { }, { }, { })
                    }
                },
                refresh = { },
                pushForSignout = { queue.pushPending() },
                beforeLogout = { sync.signOutStep.recordOwner() },
                background = background,
                main = main,
            )()
            settle()
        }

        /** The start-up finish of an interrupted clear, with the steps the application class names, then the first drain. */
        fun startUp() {
            finishStartUpClears(markers, folder, root.previousIdentity, { queue.clearAll() }, { }, { }, { }, { }, { })
            worker.onStart()
            settle()
        }
    }
}
