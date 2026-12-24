package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.sync.PendingSealedTransport
import dev.breaker.dictation.sync.PullTransportResult
import dev.breaker.dictation.sync.SyncUploader
import dev.breaker.dictation.sync.UploadOutcome
import dev.breaker.shared.api.SyncPush
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A password change while an agent result waits, beside the sync run of the queue, through the real root, the real
 * session side and the real wiring of the waiting step. The queue's uploader sends only inside a run; the step has an
 * uploader of its own, so the change goes on with a run open and with none. The converting call of the sync module is
 * a stand-in: it lists the results and pushes a sealed one through the uploader it is handed.
 */
class WaitingCopiesBesideRunTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val push = SyncPush("0f9c4d1e-6a2b-4c3d-" + "9e8f-1a2b3c4d5e6f", 3, "sealed", null)
    private val events = mutableListOf<String>()

    /** Runs after the list is asked for and before it is given. */
    private var onList: () -> Unit = {}

    /** Notes each sync call with its token; answers the list with 200 and a push with 204. No network. */
    private val server = object : HttpTransport {
        override fun send(request: CallRequest): BytesReply {
            val token = request.headers.first { it.first == "Authorization" }.second.removePrefix("Bearer ")
            val list = request.method == CallMethod.GET
            events += (if (list) "list " else "push ") + token
            if (list) onList()
            return BytesReply(if (list) 200 else 204, ByteArray(0))
        }

        override fun open(request: CallRequest): StreamReply = throw UnsupportedOperationException("not used")
    }

    private val queue = object : PhoneQueue {
        override fun requeueKeyConflicts(): Int = 0
        override fun waitingTakes(): Int = 0
        override fun conflictTakes(): Int = 0
        override fun clearAll() = Unit
    }

    /** The sign-in transports; the change request is noted and answered with a higher key version. */
    private val auth: AuthHttp = keysSettlingHttp(hrLoginHttp(), 3).let { inner ->
        AuthHttp { request: AuthHttpRequest ->
            if (request.url.contains("/v1/auth/change-password")) {
                events += "change"
                AuthHttpReply(200, """{"key_version":4}""".toByteArray())
            } else {
                inner.send(request)
            }
        }
    }

    private val root: BreakerCompositionRoot by lazy {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> auth },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> auth },
            logoutHttp = { _ -> auth },
            cryptoService = { HrFakeCrypto() },
        ).also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        built.authService.login("ada", "pw".toCharArray())
        built.rekey.waiting = {
            convertWaitingCopiesWith({ built.credentialVault }, { address }, built.addressedSession, server) { pending, _, uploader ->
                saveWaiting(pending, uploader)
            }
        }
        built
    }

    private val sync: SessionSync by lazy {
        SessionSync(root, tmp.root, ClearMarkers(tmp.root), queue, true, ManualMain())
    }

    private fun saveWaiting(pending: PendingSealedTransport, uploader: SyncUploader): Int? {
        val listed = pending.fetch()
        if (listed !is PullTransportResult.Answered || listed.status != 200) return null
        return if (uploader.upload(push) == UploadOutcome.CONFIRMED) 0 else null
    }

    private fun change(): Int? =
        (root.authService as ServerAuthService).changePassword("pw".toCharArray(), "new-password".toCharArray())

    /** A failure here means no password change goes through while a result waits. */
    @Test
    fun `with no run open the waiting result is saved and the change goes on`() {
        assertNull("app: no run is open", sync.syncRun.session())
        assertEquals("app: the uploader of the queue sends nothing outside a run", UploadOutcome.FAILED, sync.uploader(server).upload(push))

        assertEquals("app: the change must go through", 4, change())

        assertEquals("app: the order of the calls", listOf("list tok-1", "push tok-1", "change"), events)
        assertNull("app: the step must open no run", sync.syncRun.session())
    }

    /** A failure here means the step takes the session of the run away, or needs the run. */
    @Test
    fun `with a run open the waiting result is saved and the run keeps its session`() {
        sync.syncRun.begin()

        assertEquals("app: the change must go through", 4, change())

        assertEquals("app: the order of the calls", listOf("list tok-1", "push tok-1", "change"), events)
        assertNotNull("app: the run must keep its session", sync.syncRun.session())
        assertEquals("app: the run must go on sending", UploadOutcome.CONFIRMED, sync.uploader(server).upload(push))
        sync.syncRun.end()
    }

    /** A failure here means a result of one person reaches the account of another. */
    @Test
    fun `another person who signs in during the step gets nothing and the change stops`() {
        val first = session("tok-first", 1L)
        var stored = first
        onList = { stored = session("tok-second", 2L) }

        val answer = convertWaitingCopiesWith({ root.credentialVault }, { address }, { stored }, server) { pending, _, uploader ->
            saveWaiting(pending, uploader)
        }

        assertNull("app: the change must stop", answer)
        assertEquals("app: only the list of the first person is asked for", listOf("list tok-first"), events)
    }

    private fun session(token: String, accountId: Long): AddressedSession =
        AddressedSession(address, AuthSession("u$accountId", "user", token, UserRole.USER, setOf(TokenScope.TRANSCRIBE), accountId))
}
