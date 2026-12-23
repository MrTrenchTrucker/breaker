package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.usecase.DictateUseCase
import dev.breaker.dictation.core.usecase.SendUseCase
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A recording of one person is never offered to, or sent for, another person who signs in on the same phone. The
 * runner, the use case, the kept take and the account-change guard are the real ones, and the sign-in is a return
 * from the browser through the real root (account 7).
 */
internal class KeptTakeAccountChangeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** A server engine that counts its calls, runs [during] once inside a call and answers [result]. */
    private class ScriptedEngine(var result: SttResult) : SttEngine {
        var calls = 0
        var during: () -> Unit = { }
        override fun transcribe(request: SttRequest): SttResult {
            calls += 1
            val step = during
            during = { }
            step()
            return result
        }
    }

    private val server = ScriptedEngine(SttResult.failure(SttError.SERVER_UNREACHABLE, "The server did not answer."))
    private val settings = FakeSettingsStore(AppSettings(mode = SttMode.AUTO))
    private val audio = FakeAudioSource()
    private val controller = DictationServiceController(SwitchPermission(true), RecordingLauncher())
    private val kept = KeptTake({ 1_000L }, { settings.load().mode })
    private val committer = FakeCommitter()
    private val history = RecordingHistoryStore()

    /** Runs once inside the guard, after the history of the first person is cleared. */
    private var afterTheRows: () -> Unit = { }
    private var offered: FloatArray? = null
    private val runner: DictationRunner

    init {
        val dictate = DictateUseCase(
            settings = settings,
            probe = FakeProbe(reachable = true),
            localEngine = FakeSttEngine(SttResult.failure(SttError.LOCAL_MODEL_MISSING, "No model installed.")),
            serverEngine = server,
            serverFormatter = CountingFormatter(),
            wavEncoder = FixedWavEncoder(),
            clock = fixedClock,
            ids = SequenceIds(),
            localFormatter = CountingFormatter(),
        )
        dictate.onFailedAudio = { a -> offered = a; kept.keep(a) }
        runner = DictationRunner(dictate, SendUseCase(committer, history), audio, controller, null)
        runner.kept = kept
        controller.adopt()
    }

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val link: String = "breaker://handoff?code=" + HR_CODE
    private val exchangeHttp =
        HrHttp { AuthHttpReply(200, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray()) }
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }
    private val guard by lazy {
        localAccountChangeGuard(
            tmp.root, ClearMarkers(tmp.root), { }, { }, { history.saved.clear(); afterTheRows() }, { }, { },
            clearKept = { runner.accountChanged() },
        )
    }
    private val root: BreakerCompositionRoot by lazy {
        BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(hrLoginHttp(), 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> exchangeHttp },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        ).also {
            it.accountChangeGuard = { guard }
            it.settingsStore.save(AppSettings().copy(serverUrl = address))
        }
    }

    /** [accountId] is signed in on this phone and is its owner. */
    private fun signedIn(accountId: Long) {
        val record = "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$address\",\"account_id\":$accountId}"
        root
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(record)
        ownerFile.write(accountId)
    }

    private fun signOut() {
        root.authService.logout()
        runner.clearKept()
    }

    /** Account 7 signs in through the browser. */
    private fun sevenSignsIn() {
        root.signInHolder.begin()
        assertTrue("app: the return must be handled", root.handoffReturnFlow.handle("android.intent.action.VIEW", link))
        assertEquals("app: the sign-in did not end", OwnerState.Known(7L), ownerFile.read())
    }

    private fun startTake() {
        runner.begin()
        audio.deliver(speech())
    }

    private fun assertNothingOfTheFirstPerson(callsSoFar: Int) {
        assertEquals("app: the second person is offered the recording", KeptState.NONE, runner.keptState())
        assertTrue("app: the second person can send the recording", runner.retryKept() is FinishResult.Failed)
        assertEquals("app: the recording went out for the second person", callsSoFar, server.calls)
        assertNoTextOfTheFirstPerson()
    }

    private fun assertNoTextOfTheFirstPerson() {
        assertNull("app: the text can be sent for the second person", runner.send())
        assertEquals("app: the text reached the field of the second person", 0, committer.commits)
        assertTrue("app: the text is in the history of the second person", history.saved.isEmpty())
        assertEquals("app: the runner is not ready for a new take", DictationState.IDLE, runner.sessionState)
    }

    @Test
    fun `a take that fails after the sign-out is gone when another person signs in`() {
        signedIn(1L)
        startTake()
        signOut()
        runner.finish()
        assertEquals("app: the take must be kept for its own person", KeptState.KEPT, runner.keptState())
        sevenSignsIn()
        assertNothingOfTheFirstPerson(1)
        assertTrue("app: the audio must be overwritten", offered!!.all { it == 0.0f })
    }

    @Test
    fun `a take that ends after another person signed in is not kept`() {
        signedIn(1L)
        startTake()
        signOut()
        sevenSignsIn()
        server.result = SttResult.Success("hello again")
        assertTrue("app: the take of the first person gave a text", runner.finish() is FinishResult.Failed)
        assertNothingOfTheFirstPerson(0)
        assertEquals("app: the microphone must be stopped once", 1, audio.stops)
        assertEquals("app: the next person cannot begin a take", BeginResult.Recording, runner.begin())
    }

    @Test
    fun `the text of a take that is written down through the account change is thrown away`() {
        signedIn(1L)
        startTake()
        server.result = SttResult.Success("hello again")
        server.during = { signOut(); sevenSignsIn() }
        assertTrue("app: the text reaches the second person", runner.finish() is FinishResult.Failed)
        assertNothingOfTheFirstPerson(1)
    }

    @Test
    fun `a take that ends after the history is cleared and before the sign-in is stored leaves nothing`() {
        signedIn(1L)
        startTake()
        server.result = SttResult.Success("hello again")
        afterTheRows = { runner.finish(); runner.send() }
        sevenSignsIn()
        assertNothingOfTheFirstPerson(0)
    }

    @Test
    fun `the same person who signs in again gets the text of a running take`() {
        signedIn(7L)
        startTake()
        signOut()
        sevenSignsIn()
        server.result = SttResult.Success("hello again")
        assertTrue("app: the person lost their own take", runner.finish() is FinishResult.ReadyToSend)
        assertTrue("app: the text must be typed", runner.send()!!.isCommitted)
        assertEquals("app: the text must be saved", 1, history.saved.size)
    }

    @Test
    fun `a retry that fails after the sign-out is not kept again`() {
        signedIn(1L)
        startTake()
        runner.finish()
        server.during = { signOut() }
        runner.retryKept()
        assertEquals("app: the recording outlives the sign-out", KeptState.NONE, runner.keptState())
        assertTrue("app: the audio must be overwritten", offered!!.all { it == 0.0f })
    }

    @Test
    fun `a take that is being written down through the account change is not kept`() {
        signedIn(1L)
        startTake()
        server.during = { signOut(); sevenSignsIn() }
        runner.finish()
        assertNothingOfTheFirstPerson(1)
    }

    @Test
    fun `a late failure is not kept when the next person has begun a take`() {
        signedIn(1L)
        startTake()
        server.during = { signOut(); runner.cancel(); sevenSignsIn(); runner.begin() }
        runner.finish()
        assertEquals("app: the second person is offered the recording", KeptState.NONE, runner.keptState())
    }

    @Test
    fun `an account change without a sign-out drops the recording`() {
        signedIn(1L)
        startTake()
        runner.finish()
        assertEquals(KeptState.KEPT, runner.keptState())
        sevenSignsIn()
        assertNothingOfTheFirstPerson(1)
    }

    @Test
    fun `an account change by password drops the recording`() {
        ownerFile.write(1L)
        startTake()
        runner.finish()
        guard.beforeStore(2L, PreviousIdentity.None)
        guard.commit()
        assertNothingOfTheFirstPerson(1)
    }

    @Test
    fun `the same person who signs in again keeps the recording and can send it`() {
        signedIn(7L)
        startTake()
        signOut()
        runner.finish()
        sevenSignsIn()
        assertEquals("app: the person lost their own recording", KeptState.KEPT, runner.keptState())
        server.result = SttResult.Success("hello again")
        assertTrue("app: the person cannot send their own recording", runner.retryKept() is FinishResult.ReadyToSend)
    }

    @Test
    fun `the next person keeps a failed take of their own`() {
        signedIn(1L)
        signOut()
        sevenSignsIn()
        startTake()
        runner.finish()
        assertEquals("app: the take of the person in use is lost", KeptState.KEPT, runner.keptState())
    }

    @Test
    fun `a retry that fails through the account change is not kept`() {
        signedIn(1L)
        startTake()
        runner.finish()
        server.during = { sevenSignsIn() }
        runner.retryKept()
        assertNothingOfTheFirstPerson(2)
        assertTrue("app: the audio must be overwritten", offered!!.all { it == 0.0f })
    }

    @Test
    fun `the text of a retry that ends after the account change is thrown away`() {
        signedIn(1L)
        startTake()
        runner.finish()
        server.result = SttResult.Success("hello again")
        server.during = { sevenSignsIn() }
        assertTrue("app: the text reaches the second person", runner.retryKept() is FinishResult.Failed)
        assertNoTextOfTheFirstPerson()
    }
}
