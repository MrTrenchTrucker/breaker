package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The reset completer decision, over a real root built the way the change-password mount test builds one, and over a
 * service that is not the server service. The mount itself needs an Activity, so only the completer decision is tested.
 */
class ResetMountTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val crypto = HrFakeCrypto()

    /** A service that is not the server service: every call is refused by the fake, so nothing reaches a server. */
    private class RstOtherAuth : AuthService {
        override fun register(username: String, password: CharArray): AuthSession = throw IllegalStateException("not used")

        override fun login(username: String, password: CharArray): AuthSession = throw IllegalStateException("not used")

        override fun logout() {}

        override fun currentSession(): AuthSession? = null
    }

    private fun root(): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(hrLoginHttp(), 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { crypto },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    @Test
    fun `a service that is not the server service has no completer`() {
        assertNull(completerOf(RstOtherAuth()))
    }

    @Test
    fun `the real root's server service has a completer`() {
        assertNotNull(completerOf(root().authService))
    }
}
