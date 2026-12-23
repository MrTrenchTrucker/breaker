package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.ConnectivityProbe
import dev.breaker.dictation.core.port.SttEngine
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The question whether the server answers can take seconds, and another person can sign in while it is open. The
 * request after it would carry the key of that person, so the real component must not make it.
 */
internal class OwnTakeEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val server = ServerLinkEngine()
    private val phone = FakeSttEngine(SttResult.failure(SttError.LOCAL_MODEL_MISSING, "No model installed."))

    /** One take through the real component; [whileAsking] runs while the phone looks for the server. */
    private fun take(whileAsking: (DictationRunner) -> Unit): FinishResult {
        lateinit var rig: ServerWaitRig
        val probe = object : ConnectivityProbe {
            override fun isServerReachable(): Boolean {
                whileAsking(rig.runner)
                return true
            }
        }
        rig = ServerWaitRig(SttMode.AUTO, server, phone, ServerWaitHolder { 0L }, probe)
        try {
            rig.listen()
            return rig.runner.finish()
        } finally {
            rig.close()
        }
    }

    @Test
    fun `no request leaves when another person signs in while the phone looks for the server`() {
        val end = take { it.accountChanged() }
        assertEquals("app: the recording went out for the second person", 0, server.calls)
        assertTrue("app: the take of the first person gave a text", end is FinishResult.Failed)
    }

    @Test
    fun `the request leaves when the account stays`() {
        val end = take { }
        assertEquals("app: the take must be sent", 1, server.calls)
        assertTrue("app: the take gave no text", end is FinishResult.ReadyToSend)
    }

    /** The keys the engine reads in one take through the real root; [beforeTheKey] runs after the engine is asked and before it reads the key. */
    private fun keysRead(beforeTheKey: (DictationRunner) -> Unit): List<String?> {
        val key = SecretKeySpec(ByteArray(32) { 3 }, "AES")
        val address = "https://example.test"
        val mic = ScriptedMic()
        val keys: MutableList<String?> = mutableListOf()
        lateinit var root: BreakerCompositionRoot
        root = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = serverLinkArmed(),
            committer = FakeCommitter(),
            micSource = mic,
            serverEngineFactory = { target ->
                object : SttEngine {
                    override fun transcribe(request: SttRequest): SttResult {
                        beforeTheKey(root.dictation.runner)
                        keys.add(target().key)
                        return SttResult.Success("seen")
                    }
                }
            },
            keySupplier = { key },
        )
        root.settingsStore.save(AppSettings().copy(mode = SttMode.SERVER, serverUrl = address))
        val record = "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$address\",\"account_id\":7}"
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { key }).save(record)
        try {
            serverLinkOneTake(root) { awaitBounded("the capture to read twice", mic.secondReadEntered) }
        } finally {
            root.dictation.close()
        }
        return keys
    }

    @Test
    fun `a take that waits for a sign-in under way does not get the key of the next person`() {
        assertEquals("app: the recording goes out with the key of the second person", listOf<String?>(null), keysRead { it.accountChanged() })
    }

    @Test
    fun `a take of the account in use gets its key`() {
        assertEquals("app: the take has no key", listOf<String?>("tok"), keysRead { })
    }
}
