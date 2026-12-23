package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.updater.ApkInstaller
import dev.breaker.dictation.updater.HeldOffer
import dev.breaker.dictation.updater.InstallResult
import dev.breaker.dictation.updater.TimerScheduler
import dev.breaker.dictation.updater.UpdateTimes
import dev.breaker.dictation.updater.Updater
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The dropped-offer callback through the app wiring and the real kept file. */
class OfferDroppedWiringTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val offered = ReleaseInfo("1.4.2", "https://example.test/app.apk", "aaaa", "bbbb", "notes")
    private var dropped = 0

    private object NoRelease : HttpTransport {
        override fun send(request: CallRequest): BytesReply =
            BytesReply(404, "{\"error\":\"not_found\",\"message\":\"No release yet\"}".toByteArray(Charsets.UTF_8))

        override fun open(request: CallRequest): StreamReply = throw IllegalStateException("no stream in this test")
    }

    private object NoTimes : UpdateTimes {
        override fun lastCheckAtMs(): Long? = null

        override fun recordCheckAtMs(atMs: Long) {
        }

        override fun recordUpdateAtMs(atMs: Long) {
        }
    }

    private object NoWait : TimerScheduler {
        override fun scheduleOnce(afterMs: Long, task: Runnable) {
        }

        override fun cancel() {
        }
    }

    private fun updater(installedCode: Long): Updater {
        val store = HeldOfferFile(File(tmp.root, "updater"))
        store.save(HeldOffer(offered, 2L))
        return buildAppUpdater(
            transport = NoRelease,
            serverUrl = { "https://example.test/" },
            apkFolder = { tmp.root },
            pinnedKeys = emptyList(),
            isAdmin = { false },
            installedVersionCode = { installedCode },
            installedVersionName = { "1.0.0" },
            installer = ApkInstaller { InstallResult.Started },
            times = NoTimes,
            nowMs = { 1000L },
            scheduler = NoWait,
            onInstallResult = { },
            onUpdateAvailable = { },
            heldOffers = store,
            onOfferDropped = { dropped += 1 },
        )
    }

    @Test
    fun `a withdrawn update reaches the app callback`() {
        val updater = updater(1L)
        assertEquals("app: the offer is held and nothing is told", offered, updater.heldOffer())
        assertEquals("app: nothing is dropped by the read", 0, dropped)
        assertTrue("app: the server has no release", updater.checker.check(false) is UpdateCheckResult.UpToDate)
        assertEquals("app: the withdrawn update is told", 1, dropped)
    }

    @Test
    fun `an installed update reaches the app callback`() {
        assertNull("app: the installed update is not held", updater(2L).heldOffer())
        assertEquals("app: the installed update is told", 1, dropped)
    }
}
