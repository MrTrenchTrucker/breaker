package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.sync.RekeyPassCounts
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A password sign-in and the rekey finish through the real root. The root builds the auth service over its own
 * credential vault and its own converter, so a held previous key is finished by the pass that the app sets on the
 * root. Over the same fake transports and software key as the hand-off tests, with real files.
 */
class RekeyEndToEndThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val crypto = HrFakeCrypto()
    private val idleHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val loginHttp = hrLoginHttp()

    private fun root(): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(loginHttp, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> idleHttp },
            logoutHttp = { _ -> idleHttp },
            cryptoService = { crypto },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    /** Stores the keys at version 3 with the previous data key at version 2 still held, as an unfinished re-key leaves them. */
    private fun holdPreviousKey(built: BreakerCompositionRoot) {
        built.credentialVault.saveKeys(
            AccountKeys(
                DataEncryptionKey(ByteArray(32) { (it + 10).toByte() }),
                BoxPrivateKey(ByteArray(32) { (it + 100).toByte() }),
            ),
            3,
            PreviousKeySlot.Set(2, ByteArray(32) { (it + 70).toByte() }),
        )
    }

    @Test
    fun `a password sign-in with a held previous key finishes it through the root's pass`() {
        val built = root()
        holdPreviousKey(built)
        val passCalls = AtomicInteger()
        built.rekey.pass = {
            passCalls.incrementAndGet()
            RekeyPassCounts(converted = 1, left = 0)
        }
        built.authService.login("ada", "pw".toCharArray())
        val auth = built.authService as ServerAuthService
        assertTrue("wiring: the held previous key must survive the sign-in", auth.hasUnfinishedRekey())
        built.rekey.finish()
        assertTrue("wiring: the finish must run the root's pass at least once", passCalls.get() >= 1)
        assertFalse("wiring: a finished pass must drop the held previous key", auth.hasUnfinishedRekey())
    }

    @Test
    fun `a finish whose pass converts nothing keeps the held previous key`() {
        val built = root()
        holdPreviousKey(built)
        built.rekey.pass = { RekeyPassCounts(converted = 0, left = 3) }
        built.authService.login("ada", "pw".toCharArray())
        built.rekey.finish()
        assertTrue(
            "wiring: a pass that converts nothing must keep the held previous key",
            (built.authService as ServerAuthService).hasUnfinishedRekey(),
        )
    }
}
