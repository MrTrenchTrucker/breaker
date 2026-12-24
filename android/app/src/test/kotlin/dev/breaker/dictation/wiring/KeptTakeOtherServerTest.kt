package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Every server counts its accounts from one, so account 7 of one server is not account 7 of another. This is the
 * phone of a build without sync: the account-change guard is the only check between two people. The root, its session,
 * its dictation parts and the browser sign-in are the real ones; the microphone and the engine are not.
 */
internal class KeptTakeOtherServerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val firstAddress = "https://first.test"
    private val secondAddress = "https://second.test"
    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val mic = ScriptedMic()
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }

    /** The key of each request that left the phone. The real engine sends nothing without a key, and so does this one. */
    private val sent: MutableList<String> = mutableListOf()
    private var beforeTheKey: () -> Unit = { }
    private var whileSending: () -> Unit = { }
    private var answer: SttResult = SttResult.failure(SttError.SERVER_UNREACHABLE, "The server did not answer.")

    private val root: BreakerCompositionRoot by lazy {
        BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = serverLinkArmed(),
            committer = FakeCommitter(),
            micSource = mic,
            serverEngineFactory = { target ->
                object : SttEngine {
                    override fun transcribe(request: SttRequest): SttResult {
                        beforeTheKey()
                        val key = target().key ?: return SttResult.failure(SttError.OTHER, "The server key is not set.")
                        sent.add(key)
                        whileSending()
                        return answer
                    }
                }
            },
            authHttp = { _ -> keysSettlingHttp(hrLoginHttp(), 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ ->
                HrHttp { AuthHttpReply(200, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray()) }
            },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        ).also {
            it.accountChangeGuard = { guard }
            it.keepFailedServerTakeHint = { true }
        }
    }
    private val runner: DictationRunner get() = root.dictation.runner
    private val guard by lazy {
        localAccountChangeGuard(
            tmp.root, ClearMarkers(tmp.root), { }, { }, { }, { }, { },
            clearKept = { runner.accountChanged() },
            onSignIn = { runner.kept?.signInAt(root.serverUrl()) },
        )
    }

    @After
    fun close() = root.dictation.close()

    private fun useServer(address: String) =
        root.settingsStore.save(AppSettings().copy(mode = SttMode.SERVER, serverUrl = address))

    /** Account 7 of the first server is signed in and has begun a take. */
    private fun takeAtTheFirstServer() {
        useServer(firstAddress)
        val record = "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$firstAddress\",\"account_id\":7}"
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(record)
        ownerFile.write(7L)
        assertEquals(BeginResult.Recording, runner.begin())
        awaitBounded("the capture to read twice", mic.secondReadEntered)
    }

    private fun failedTakeIsKept() {
        takeAtTheFirstServer()
        runner.finish()
        assertEquals("app: the take must be kept for its own person", KeptState.KEPT, runner.keptState())
        assertEquals("app: the take must go out with the key of its person", listOf("tok"), sent)
    }

    private fun signOut() {
        root.authService.logout()
        runner.clearKept()
    }

    /** Account 7 of the server at [address] signs in through the browser. */
    private fun sevenSignsInAt(address: String) {
        useServer(address)
        root.signInHolder.begin()
        val link = "breaker://handoff?code=$HR_CODE"
        assertTrue("app: the return must be handled", root.handoffReturnFlow.handle("android.intent.action.VIEW", link))
        assertEquals("app: the sign-in did not end", SignInReturnState.TAKEN, root.signInReturnStore.take())
    }

    private fun assertNothingIsOffered(sentSoFar: List<String>) {
        assertEquals("app: the person of the second server is offered the recording", KeptState.NONE, runner.keptState())
        assertTrue("app: the person of the second server can send it", runner.retryKept() is FinishResult.Failed)
        assertEquals("app: the recording went out for the second server", sentSoFar, sent)
        assertNull("app: the text can be sent for the person of the second server", runner.send())
    }

    @Test
    fun `the same account number on another server means the account has left`() {
        takeAtTheFirstServer()
        val kept = checkNotNull(runner.kept)
        assertEquals("app: the account left before anybody signed in", false, kept.accountLeft())
        sevenSignsInAt(secondAddress)
        assertEquals("app: the account number must be the same", OwnerState.Known(7L), ownerFile.read())
        assertEquals("app: account 7 of the first server counts as account 7 of the second", true, kept.accountLeft())
    }

    @Test
    fun `a kept recording is not offered to the same account number on another server`() {
        failedTakeIsKept()
        sevenSignsInAt(secondAddress)
        assertNothingIsOffered(listOf("tok"))
    }

    @Test
    fun `a take that fails after the sign-out is not offered to the same account number on another server`() {
        takeAtTheFirstServer()
        signOut()
        runner.finish()
        assertEquals("app: the take must be kept for its own person", KeptState.KEPT, runner.keptState())
        sevenSignsInAt(secondAddress)
        assertNothingIsOffered(listOf())
    }

    @Test
    fun `a running take is not sent for the same account number on another server`() {
        takeAtTheFirstServer()
        signOut()
        sevenSignsInAt(secondAddress)
        assertTrue("app: the take gave a text", runner.finish() is FinishResult.Failed)
        assertTrue("app: the microphone must be off", mic.closed.isCompleted)
        assertNothingIsOffered(listOf())
    }

    @Test
    fun `a take that waits for a sign-in at another server does not get its key`() {
        takeAtTheFirstServer()
        beforeTheKey = { sevenSignsInAt(secondAddress) }
        assertTrue("app: the take gave a text", runner.finish() is FinishResult.Failed)
        assertNothingIsOffered(listOf())
    }

    @Test
    fun `the text of a retry that ends after a sign-in at another server is thrown away`() {
        failedTakeIsKept()
        answer = SttResult.Success("hello again")
        whileSending = { sevenSignsInAt(secondAddress) }
        assertTrue("app: the text reaches the person of the second server", runner.retryKept() is FinishResult.Failed)
        assertNothingIsOffered(listOf("tok", "tok"))
    }

    @Test
    fun `nothing leaves between the new address and the sign-in`() {
        failedTakeIsKept()
        useServer(secondAddress)
        assertTrue("app: the retry must fail without a session", runner.retryKept() is FinishResult.Failed)
        assertEquals("app: the recording went to an address nobody is signed in at", listOf("tok"), sent)
    }

    @Test
    fun `the same person at the same address keeps the recording and can send it`() {
        failedTakeIsKept()
        sevenSignsInAt(firstAddress)
        assertEquals("app: the person lost their own recording", KeptState.KEPT, runner.keptState())
        answer = SttResult.Success("hello again")
        assertTrue("app: the person cannot send their own recording", runner.retryKept() is FinishResult.ReadyToSend)
        assertEquals("app: the retry must carry the new key", listOf("tok", HR_SESSION_TEXT), sent)
    }

    @Test
    fun `the same person at the same address gets the text of a running take`() {
        takeAtTheFirstServer()
        signOut()
        sevenSignsInAt(firstAddress)
        answer = SttResult.Success("hello again")
        assertTrue("app: the person lost their own take", runner.finish() is FinishResult.ReadyToSend)
    }

    @Test
    fun `an address that moves without a sign-in costs nobody a recording`() {
        failedTakeIsKept()
        useServer(secondAddress)
        assertEquals("app: the recording went with the address", KeptState.KEPT, runner.keptState())
        useServer(firstAddress)
        answer = SttResult.Success("hello again")
        assertTrue("app: the person cannot send their own recording", runner.retryKept() is FinishResult.ReadyToSend)
    }
}
