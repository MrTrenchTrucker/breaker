package dev.breaker.dictation

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.wiring.FakeCommitter
import dev.breaker.dictation.wiring.PendingSealedHttpTransport
import dev.breaker.dictation.wiring.sealedSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A history that holds nothing: the root only needs an instance. */
private class SsrHistory : HistoryStore {
    override fun save(transcription: Transcription) = Unit
    override fun list(limit: Int): List<Transcription> = emptyList()
    override fun delete(id: String): Boolean = false
}

/**
 * The composition root's sealed sync parts (issue #19): with sync off it builds neither the record
 * keys port nor the pending-sealed fetch; with sync on it builds the crypto module's RecordKeysImpl
 * and the app's pending fetch. Plain JVM over a temporary folder: no Android, no network, no keys.
 */
class SealedSyncRootTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun root() = BreakerCompositionRoot(
        filesDir = tmp.getRoot(),
        historyStore = SsrHistory(),
        committer = FakeCommitter(),
    )

    @Test
    fun `with sync off the root hands the queue neither part`() {
        val parts = root().sealedSync(false)
        assertNull("android_app: sync off must build no record keys port", parts.keys)
        assertNull("android_app: sync off must build no pending-sealed fetch", parts.pending)
    }

    @Test
    fun `with sync on the root hands the queue the record keys and the pending fetch`() {
        val parts = root().sealedSync(true)
        assertTrue("android_app: sync on must build RecordKeysImpl", parts.keys is RecordKeysImpl)
        assertTrue("android_app: sync on must build the pending-sealed fetch", parts.pending is PendingSealedHttpTransport)
    }

    @Test
    fun `a root with no stored keys reports key version 0 so nothing is pushed`() {
        assertEquals("android_app: no keys file must read as key version 0", 0, root().sealedSync(true).keys!!.currentKeyVersion())
    }
}
