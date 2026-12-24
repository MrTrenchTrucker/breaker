package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.crypto.AccountKeyServiceImpl
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import javax.crypto.spec.SecretKeySpec
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * The real root over one fake server, with a software key for the files and a quick key derivation: the set-up
 * that the re-key tests share.
 */
abstract class RekeyRealPartsFixture {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    internal val server = RekeyFakeServer()
    internal val ada = FakeAccount("ada", 7L, "first", 1).also { server.add(it) }
    internal val bob = FakeAccount("bob", 9L, "bobs", 4).also { server.add(it) }
    internal val ids = listOf(1, 2, 3).map { "00000000-0000-4000-8000-00000000000$it" }

    internal fun root(crypto: () -> CryptoService = ::defaultCryptoService): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> server },
            keyDerivation = { QuickDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> server },
            logoutHttp = { _ -> server },
            cryptoService = crypto,
        ).also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = "https://example.test"))
        built.rekey.newPass = { resealPass(built, server) { false } }
        return built
    }

    internal fun auth(built: BreakerCompositionRoot) = built.authService as ServerAuthService

    internal fun recordKeys(built: BreakerCompositionRoot) =
        RecordKeysImpl(AccountKeyServiceImpl(), built.credentialVault)

    internal fun text(clientId: String) = "the words of $clientId".toByteArray()

    /** Signs ada in and stores one row for each of [clientIds], sealed with the key of the account. */
    internal fun signedInWithRows(
        clientIds: List<String> = ids,
        crypto: () -> CryptoService = ::defaultCryptoService,
    ): BreakerCompositionRoot {
        val built = root(crypto)
        built.authService.login("ada", "first".toCharArray())
        for (clientId in clientIds) {
            val sealed = recordKeys(built).seal(clientId, text(clientId))!!
            ada.put(clientId, sealed.keyVersion, sealed.encrypted)
        }
        bob.put("00000000-0000-4000-8000-0000000000bb", 4, "bobs own row")
        return built
    }

    internal fun change(built: BreakerCompositionRoot, from: String, to: String): Int? =
        auth(built).changePassword(from.toCharArray(), to.padEnd(12, '.').toCharArray())

    internal fun versions() = ada.rows.values.map { it.keyVersion }
}
