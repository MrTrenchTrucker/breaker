package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A history that keeps nothing: only the guard's clear calls reach it. */
private class QuietHistory : HistoryStore {
    override fun save(transcription: Transcription) {
        // Not exercised: the sign-in clears rows through the guard.
    }

    override fun list(limit: Int): List<Transcription> = emptyList()

    override fun delete(id: String): Boolean = true
}

/**
 * An account change driven through the real root with the guard the app builds (the same factory the application
 * class calls, with its training clear): the voice training data of the account that was there and the installed
 * user model are gone after a sign-in as another account, and stay when the same account signs in again.
 * Plain JVM; no Android class is built. Not tried on a phone.
 */
class TrainingClearThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val view = "android.intent.action.VIEW"
    private val link: String = "breaker://handoff?code=" + HR_CODE
    private val exchangeHttp =
        HrHttp { AuthHttpReply(200, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray()) }
    private val logoutHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val loginHttp = hrLoginHttp()
    private val crypto = HrFakeCrypto()
    private val history = QuietHistory()
    private val markers by lazy { ClearMarkers(tmp.root) }
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }

    private val guard: LocalAccountChangeGuard by lazy {
        localAccountChangeGuard(tmp.root, markers, { }, { }, { }, { }, { clearTrainingData(tmp.root) })
    }

    private val legacySix =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$address\"}"

    private fun seven(idText: String): String = legacySix.dropLast(1) + ",\"account_id\":" + idText + "}"

    private fun root(): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = history,
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(loginHttp, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> exchangeHttp },
            logoutHttp = { _ -> logoutHttp },
            cryptoService = { crypto },
        ).also { it.accountChangeGuard = { guard } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    private fun seedSession(record: String) {
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(record)
    }

    private fun signIn(built: BreakerCompositionRoot) {
        built.signInHolder.begin()
        assertTrue("wiring: the return must be handled", built.handoffReturnFlow.handle(view, link))
    }

    private fun trainingFile(): File = File(tmp.root, "$TRAINING_FOLDER/1/wake/a.wav")

    private fun installedFile(): File = File(userKeywordStore(tmp.root).directory(), "model")

    private fun seedTrainingAndModel() {
        trainingFile().parentFile.mkdirs()
        trainingFile().writeText("x")
        File(tmp.root, "$TRAINING_FOLDER/1/ledger.txt").writeText("x")
        installedFile().parentFile.mkdirs()
        installedFile().writeText("x")
    }

    @Test
    fun `signing in as another account removes the training data and the installed model`() {
        val built = root()
        seedSession(seven("1"))
        seedTrainingAndModel()
        signIn(built)
        assertFalse("app: the previous account's samples survived the account change", trainingFile().exists())
        assertFalse("app: the training folder survived the account change", File(tmp.root, TRAINING_FOLDER).exists())
        assertFalse("app: the installed model survived the account change", installedFile().exists())
        assertEquals("app: the new owner was not recorded", OwnerState.Known(7L), ownerFile.read())
        assertFalse("app: the sign-in marker was left set", markers.signInClearMarkerIsSet())
    }

    @Test
    fun `signing in as another account when the previous identity cannot be read also removes them`() {
        val built = root()
        seedSession(legacySix)
        seedTrainingAndModel()
        signIn(built)
        assertFalse("app: the samples survived a legacy identity change", trainingFile().exists())
        assertFalse("app: the installed model survived a legacy identity change", installedFile().exists())
    }

    @Test
    fun `signing in again as the same account keeps the training data and the installed model`() {
        val built = root()
        seedSession(seven("7"))
        ownerFile.write(7L)
        seedTrainingAndModel()
        signIn(built)
        assertTrue("app: the same account lost its samples", trainingFile().exists())
        assertTrue("app: the same account lost its installed model", installedFile().exists())
    }
}
