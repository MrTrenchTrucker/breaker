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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A recording history for the account-change test: it keeps the rows and counts each clear. */
private class FdHistory : HistoryStore {
    val rows: MutableList<String> = ArrayList()
    var clearAllCalls = 0
    var tombstoneClears = 0

    override fun save(transcription: Transcription) {
        // Not exercised here: the rows are seeded directly and cleared by the guard.
    }

    override fun list(limit: Int): List<Transcription> = emptyList()

    override fun delete(id: String): Boolean = true

    fun clearAll() {
        clearAllCalls += 1
        rows.clear()
    }

    fun clearAllTombstones() {
        tombstoneClears += 1
    }
}

/**
 * F-D: an account change driven through the real root with the real guard. Session A on disk and rows
 * seeded, then a sign-in as B: the rows are gone, the owner is B, the sign-in marker is cleared and
 * the session gate reads again. Proven for a known previous identity and for a legacy one.
 */
class AccountChangeGuardThroughRootTest {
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

    private val history = FdHistory()
    private val markers by lazy { ClearMarkers(tmp.root) }
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }
    private val guard: LocalAccountChangeGuard by lazy {
        LocalAccountChangeGuard(
            ownerFile = ownerFile,
            markerFile = markers.signInMarkerFile,
            clearQueue = { },
            clearCursor = { },
            clearRows = { history.clearAll() },
            clearTombstones = { history.clearAllTombstones() },
            clearTraining = { },
        )
    }

    private val server = address
    private val legacySix =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$server\"}"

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

    private fun signInAsB(built: BreakerCompositionRoot) {
        built.signInHolder.begin()
        assertTrue("wiring: the return must be handled", built.handoffReturnFlow.handle(view, link))
    }

    private fun assertAccountChangeCleared(built: BreakerCompositionRoot) {
        assertTrue("F-D: the previous rows must be gone", history.rows.isEmpty())
        assertEquals("F-D: the rows must be cleared once", 1, history.clearAllCalls)
        assertEquals("F-D: the tombstones must be cleared once", 1, history.tombstoneClears)
        assertEquals("F-D: the owner must be the new account", OwnerState.Known(7L), ownerFile.read())
        assertFalse("F-D: the sign-in marker must be cleared", markers.signInClearMarkerIsSet())
        val gate = markers.sessionGate { built.addressedSession()?.session }
        assertNotNull("F-D: the session gate must read again", gate())
    }

    @Test
    fun `an account change with a known previous identity clears the rows and records the new owner`() {
        val built = root()
        seedSession(seven("1"))
        history.rows.add("note-a")
        history.rows.add("note-b")
        signInAsB(built)
        assertAccountChangeCleared(built)
    }

    @Test
    fun `an account change with a legacy previous identity clears the rows and records the new owner`() {
        val built = root()
        seedSession(legacySix)
        history.rows.add("note-a")
        history.rows.add("note-b")
        signInAsB(built)
        assertAccountChangeCleared(built)
    }
}