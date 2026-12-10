package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.stt.server.ServerTarget
import dev.breaker.dictation.stt.server.SttServerEngine
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The wait saved in the settings file reaches the server engine's target, read on each call. */
class ServerWaitRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `the saved server wait reaches the engine target and a later save changes the next read`() {
        var captured: (() -> ServerTarget)? = null
        val root = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = serverLinkArmed(),
            committer = FakeCommitter(),
            serverEngineFactory = { target -> captured = target; SttServerEngine(target) },
            keySupplier = { SecretKeySpec(ByteArray(32) { 3 }, "AES") },
        )
        root.settingsStore.save(AppSettings().copy(serverUrl = "https://box.test", serverWaitSeconds = 45))
        root.dictation
        assertEquals(45, captured!!().waitSeconds)

        root.settingsStore.save(AppSettings().copy(serverUrl = "https://box.test", serverWaitSeconds = 7))
        assertEquals(7, captured!!().waitSeconds)
    }
}
