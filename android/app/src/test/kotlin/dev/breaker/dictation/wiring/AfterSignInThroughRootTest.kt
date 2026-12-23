package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.gates.AppSourceFiles
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.sync.RekeyPassCounts
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The after-sign-in step through the real root: the service the sign-in form submits to, the website return and the
 * reset call each run the step the app sets on the root. Fake transports, a software key and real files. The mounts
 * that need an activity, and the root's sealed sync call that needs a network, are pinned in their source.
 */
class AfterSignInThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val resetPath = "/v1/auth/complete-reset"
    private val loginShaped = """{"token":"tok-reset","role":"user","key_version":0,"account_id":1}"""
    private val loginHttp = hrLoginHttp()
    private var exchangeStatus = 200
    private var resetStatus = 200
    private val events = mutableListOf<String>()

    private fun root(): BreakerCompositionRoot {
        val http = HrHttp { url -> if (url.contains(resetPath)) AuthHttpReply(resetStatus, loginShaped.toByteArray()) else AuthHttpReply(200, ByteArray(0)) }
        return build(http)
    }

    private fun build(auth: HrHttp): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(auth, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ ->
                HrHttp { AuthHttpReply(exchangeStatus, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray()) }
            },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        ).also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = "https://example.test"))
        built.rekey.afterSignIn = { events += "after" }
        return built
    }

    /** Leaves an unfinished re-key behind and records the pass that finishes it. */
    private fun holdPreviousKey(built: BreakerCompositionRoot) {
        built.credentialVault.saveKeys(
            AccountKeys(DataEncryptionKey(ByteArray(32) { 4 }), BoxPrivateKey(ByteArray(32) { 5 })),
            3,
            PreviousKeySlot.Set(2, ByteArray(32) { 6 }),
        )
        built.rekey.pass = {
            events += "pass"
            RekeyPassCounts(converted = 1, left = 0)
        }
    }

    private fun pinned(file: String, pin: String): Int =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/" + file)).code.split(pin).size - 1

    @Test
    fun `the mounts use the calls these tests drive`() {
        assertEquals(1, pinned("SignInHostWiring.kt", "SignInSubmitHandler(signInServiceOf(root), root.sessionLive"))
        assertEquals(1, pinned("ResetHostWiring.kt", "val completer = signInResetOf(root) ?: return null"))
        assertEquals(1, pinned("SealedSyncWiring.kt", "{ credentialVault }, serverUrl, addressedSession, onRefused = onRefused)"))
    }

    @Test
    fun `a password sign-in runs the step once, after the rekey pass`() {
        val built = build(loginHttp)
        holdPreviousKey(built)
        signInServiceOf(built).login("ada", "pw".toCharArray())
        assertTrue("wiring: the rekey pass must run", "pass" in events)
        assertEquals("wiring: the step must run once", 1, events.count { it == "after" })
        assertEquals("wiring: the step must run last", "after", events.last())
    }

    @Test
    fun `a step that throws leaves the password sign-in standing`() {
        val built = build(loginHttp)
        built.rekey.afterSignIn = { throw IllegalStateException("no drain") }
        signInServiceOf(built).login("ada", "pw".toCharArray())
        assertNotNull("wiring: the session must be stored", built.addressedSession())
    }

    @Test
    fun `a taken website return runs the step once and a refused one runs none`() {
        val built = root()
        built.signInHolder.begin()
        built.handoffReturnFlow.handle("android.intent.action.VIEW", "breaker://handoff?code=" + HR_CODE)
        assertEquals(SignInReturnState.TAKEN, built.signInReturnStore.take())
        assertEquals(listOf("after"), events)

        exchangeStatus = 401
        built.signInHolder.begin()
        built.handoffReturnFlow.handle("android.intent.action.VIEW", "breaker://handoff?code=" + HR_CODE)
        assertEquals(SignInReturnState.NOT_FINISHED, built.signInReturnStore.take())
        assertEquals("wiring: a return that is not taken must run no step", listOf("after"), events)
    }

    @Test
    fun `a taken website return runs the step after the rekey pass`() {
        val built = root()
        holdPreviousKey(built)
        built.signInHolder.begin()
        built.handoffReturnFlow.handle("android.intent.action.VIEW", "breaker://handoff?code=" + HR_CODE)
        assertEquals(SignInReturnState.TAKEN, built.signInReturnStore.take())
        assertTrue("wiring: the rekey pass must run", "pass" in events)
        assertEquals("wiring: the step must run once", 1, events.count { it == "after" })
        assertEquals("wiring: the step must run last", "after", events.last())
    }

    @Test
    fun `a completed reset runs the step once and a refused one runs none`() {
        val completer = signInResetOf(root()) ?: error("wiring: the root must give a reset call")
        completer.complete("ada", "reset-code-value".toCharArray(), "a-very-long-password".toCharArray())
        assertEquals(listOf("after"), events)

        resetStatus = 401
        assertThrows(Exception::class.java) {
            completer.complete("ada", "reset-code-value".toCharArray(), "a-very-long-password".toCharArray())
        }
        assertEquals("wiring: a refused reset must run no step", listOf("after"), events)
    }
}
