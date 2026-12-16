package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Taken hand-offs through the real root, counting the crypto services and the auth services built: the same rig
 * as the hand-off finish test, over fake transports, a fake crypto service, a software key and real files.
 */
class RekeyThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val view = "android.intent.action.VIEW"
    private val link: String = "breaker://handoff?code=" + HR_CODE
    private val crypto = HrFakeCrypto()
    private val exchangeHttp = HrHttp {
        AuthHttpReply(200, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray())
    }
    private val logoutHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val loginHttp = hrLoginHttp()
    private var cryptoBuilt = 0
    private var authBuilt = 0

    private fun root(): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> authBuilt++; keysSettlingHttp(loginHttp, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> exchangeHttp },
            logoutHttp = { _ -> logoutHttp },
            cryptoService = { cryptoBuilt++; crypto },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    @Test
    fun `a taken hand-off builds exactly one crypto service, with the rekey finish on`() {
        val built = root()
        built.signInHolder.begin()
        assertTrue("wiring: handle must answer true", built.handoffReturnFlow.handle(view, link))
        assertEquals(
            "wiring: the first return must be TAKEN",
            SignInReturnState.TAKEN,
            built.signInReturnStore.take(),
        )
        assertEquals("wiring: the rekey finish must reach the auth service", 1, authBuilt)
        assertEquals("wiring: one crypto service after the first TAKEN return", 1, cryptoBuilt)
        built.signInHolder.begin()
        assertTrue("wiring: handle must answer true", built.handoffReturnFlow.handle(view, link))
        assertEquals(
            "wiring: the second return must be TAKEN",
            SignInReturnState.TAKEN,
            built.signInReturnStore.take(),
        )
        assertEquals("wiring: the auth service is built once", 1, authBuilt)
        assertEquals("wiring: still one crypto service after the second TAKEN return", 1, cryptoBuilt)
    }
}
