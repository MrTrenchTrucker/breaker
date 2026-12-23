package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.updater.ApkInstaller
import dev.breaker.dictation.updater.HeldOffer
import dev.breaker.dictation.updater.HeldOfferStore
import dev.breaker.dictation.updater.InMemoryHeldOffers
import dev.breaker.dictation.updater.InstallResult
import dev.breaker.dictation.updater.TimerScheduler
import dev.breaker.dictation.updater.UpdateTimes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The start sequence for a person who is not an admin, on a real updater over fakes. The app's own sequence
 * sits in a file that names Android types, so [appStart] repeats its calls and OfferDroppedNoticeGateTest
 * pins their order in that file.
 */
class StartDropsNoticeTest {

    private val kept = HeldOffer(ReleaseInfo("1.4.2", "https://example.test/app.apk", "aaaa", "bbbb", "notes"), 2L)
    private val store = InMemoryHeldOffers().also { it.save(kept) }
    private val events: MutableList<String> = ArrayList()
    private var lastCheck: Long? = null

    private inner class NoServer : HttpTransport {
        override fun send(request: CallRequest): BytesReply {
            events.add("request")
            return BytesReply(503, ByteArray(0))
        }

        override fun open(request: CallRequest): StreamReply = throw IllegalStateException("no stream in this test")
    }

    private inner class Times : UpdateTimes {
        override fun lastCheckAtMs(): Long? = lastCheck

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

    private class NoLoad : HeldOfferStore {
        override fun load(): HeldOffer? = throw IllegalStateException("no load in this test")

        override fun save(offer: HeldOffer) {
        }

        override fun clear() {
        }
    }

    private fun appStart(
        installedCode: Long,
        offers: HeldOfferStore = store,
        onDropped: () -> Unit = { events.add("notice down") },
    ) {
        val notice: (ReleaseInfo) -> Unit = { events.add("notice up") }
        val updater = buildAppUpdater(
            transport = NoServer(),
            serverUrl = { "https://example.test/" },
            apkFolder = { File("unused") },
            pinnedKeys = emptyList(),
            isAdmin = { false },
            installedVersionCode = { installedCode },
            installedVersionName = { "1.4.2" },
            installer = ApkInstaller { InstallResult.Started },
            times = Times(),
            nowMs = { START_MS },
            scheduler = NoWait,
            onInstallResult = { },
            onUpdateAvailable = notice,
            heldOffers = offers,
            onOfferDropped = onDropped,
        )
        updater.heldOffer()
        updater.start()
        onOpenCheck(updater, { false }, notice)
    }

    @Test
    fun `the start after an install takes the notice down when no check is due`() {
        lastCheck = START_MS
        appStart(installedCode = 2L)
        assertEquals("app: the notice goes down once and no request is made", listOf("notice down"), events)
        assertNull("app: the installed offer is not kept", store.load())
    }

    @Test
    fun `the start leaves the notice of a newer offer up`() {
        lastCheck = START_MS
        appStart(installedCode = 1L)
        assertEquals("app: nothing is told and no request is made", emptyList<String>(), events)
        assertEquals("app: the newer offer is kept", kept, store.load())
    }

    @Test
    fun `the notice goes down before a due check asks the server`() {
        appStart(installedCode = 2L)
        assertEquals("app: the read comes first", listOf("notice down", "request"), events)
    }

    @Test
    fun `a notice that cannot be taken down does not stop the check`() {
        appStart(installedCode = 2L, onDropped = { throw IllegalStateException("no cancel in this test") })
        assertEquals("app: the due check runs", listOf("request"), events)
    }

    @Test
    fun `a kept offer that cannot be read does not stop the check`() {
        appStart(installedCode = 2L, offers = NoLoad())
        assertEquals("app: the due check runs", listOf("request"), events)
    }

    private companion object {
        const val START_MS: Long = 1_000L
    }
}
