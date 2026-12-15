package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Sign-out through the real root and the real sign-out handler: the installed user model is gone afterwards and the
 * recordings are still on the phone (only an account change clears them). The sign-out clear is the app's own
 * function, [signOutClear], with the model step the application class names; a refused model removal leaves the
 * marker set and the start-up finish takes the model out. The Application class itself cannot be built in a JVM test:
 * its lines are held by a source gate. Not tried on a phone.
 */
class SignOutClearsModelThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val logoutHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val markers by lazy { ClearMarkers(tmp.root) }
    private val steps: MutableList<String> = ArrayList()

    private val record =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$address\",\"account_id\":7}"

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
            logoutHttp = { _ -> logoutHttp },
            cryptoService = { HrFakeCrypto() },
        )
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(record)
        return built
    }

    private fun sample(): File = File(tmp.root, "$TRAINING_FOLDER/7/wake/a.wav")

    private fun model(): File = File(userKeywordStore(tmp.root).directory(), "model")

    private fun seed() {
        sample().parentFile.mkdirs()
        sample().writeText("x")
        model().parentFile.mkdirs()
        model().writeText("x")
    }

    private fun signOut(built: BreakerCompositionRoot, removeModel: () -> Unit) {
        val background = ManualBackground()
        val handler = SignOutHandler(
            authService = built.authService,
            sessionLive = built.sessionLive,
            background = background,
            main = object : MainPost { override fun post(block: () -> Unit) = block() },
            refresh = { },
            clearAll = {
                signOutClear(markers, { steps.add("queue") }, { steps.add("tombstones") }, { steps.add("cursor") }, removeModel)
            },
            pushForSignout = { },
        )
        handler.action()()
        background.runAll()
    }

    @Test
    fun `signing out removes the installed model and keeps the recordings`() {
        val built = root()
        seed()
        signOut(built) { removeInstalledModel(tmp.root) }
        assertFalse("app: the installed model survived the sign-out", model().exists())
        assertTrue("app: the sign-out cleared the recordings", sample().isFile)
        assertEquals("app: the sign-out clear did not run its steps in order", listOf("queue", "tombstones", "cursor"), steps)
        assertFalse("app: the sign-out marker was left set", markers.signOutClearMarkerIsSet())
        assertNull("app: the session was not ended", built.authService.currentSession())
    }

    @Test
    fun `a model that cannot be removed at sign-out leaves the marker set and the next start takes it out`() {
        val built = root()
        seed()
        signOut(built) { removeInstalledModel(tmp.root, removeModel = { false }) }
        assertTrue("app: the sign-out marker was cleared although the model stayed", markers.signOutClearMarkerIsSet())
        assertTrue("app: the model was removed by a refused removal", model().isFile)
        val finished = finishStartUpClears(
            markers = markers,
            filesDir = tmp.root,
            previousIdentity = built.previousIdentity,
            clearQueue = { },
            clearCursor = { },
            clearRows = { },
            clearTombstones = { },
            clearTraining = { steps.add("training") },
            clearInstalledModel = { removeInstalledModel(tmp.root) },
        )
        assertTrue("app: the start-up finish did not finish the sign-out clear", finished)
        assertFalse("app: the next start did not take the model out", model().exists())
        assertTrue("app: the start-up finish cleared the recordings", sample().isFile)
        assertFalse("app: the marker was left set", markers.signOutClearMarkerIsSet())
        assertNull("app: the sign-out finish ran the training clear", steps.firstOrNull { it == "training" })
    }
}
