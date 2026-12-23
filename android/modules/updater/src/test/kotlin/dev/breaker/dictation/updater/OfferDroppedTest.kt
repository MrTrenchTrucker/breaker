package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.http.BytesReply
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a built updater tells the app that the kept offer is dropped, and when it says nothing. */
class OfferDroppedTest {

    private val offered = ReleaseInfo("0.0.0.1", "https://example.test/app.apk", "aaaa", "bbbb", "Latest release")

    private var status = 200
    private var body = manifestText()
    private var server = "https://example.test"
    private var installedCode = 1L
    private var installedName: () -> String = { "0.0.0.0" }
    private var dropped = 0

    private fun updater(store: HeldOfferStore, onOfferDropped: () -> Unit = { dropped += 1 }): Updater = buildUpdater(
        UpdaterConfig(
            transport = FakeTransport { BytesReply(status, bytesOf(body)) },
            serverUrl = { server },
            apkFolder = { File("unused") },
            pinnedKeys = emptyList(),
            isAdmin = { false },
            installedVersionCode = { installedCode },
            installedVersionName = { installedName() },
            installer = FakeApkInstaller { InstallResult.Started },
            times = NeverCheckedTimes(),
            nowMs = { 5_000L },
            scheduler = FakeTimerScheduler(),
            onInstallResult = { },
            onUpdateAvailable = { },
            heldOffers = store,
            onOfferDropped = onOfferDropped,
        ),
    )

    private fun kept(): FakeHeldOffers = FakeHeldOffers(HeldOffer(offered, 2L))

    @Test
    fun `an up to date check tells that the offer is dropped, after the store dropped it`() {
        val store = kept()
        val seen = ArrayList<HeldOffer?>()
        body = manifestText(versionCode = "1")
        updater(store) { seen.add(store.kept) }.checker.check(false)
        assertEquals("android_updater: told once, with nothing kept", listOf<HeldOffer?>(null), seen)
    }

    @Test
    fun `a server with no release tells it too, for the daily, the immediate and the on-open check`() {
        status = 404
        body = NOT_FOUND_TEXT
        updater(kept()).checker.check(false)
        assertEquals("android_updater: the daily check", 1, dropped)
        updater(kept()).immediate.checkNow()
        assertEquals("android_updater: the immediate check", 2, dropped)
        updater(kept()).immediate.checkNowThrottled()
        assertEquals("android_updater: the on-open check", 3, dropped)
    }

    @Test
    fun `an up to date check with nothing kept tells it too`() {
        body = manifestText(versionCode = "1")
        updater(FakeHeldOffers()).checker.check(false)
        assertEquals("android_updater: a notice with no kept offer is taken down", 1, dropped)
    }

    @Test
    fun `an installed code that is equal or higher tells it once`() {
        for (installed in listOf(2L, 3L)) {
            dropped = 0
            installedCode = installed
            val updater = updater(kept())
            assertNull("android_updater: installed code $installed", updater.heldOffer())
            assertEquals("android_updater: told at installed code $installed", 1, dropped)
            updater.heldOffer()
            assertEquals("android_updater: nothing kept, nothing told again", 1, dropped)
        }
    }

    @Test
    fun `a store that cannot clear does not stop the call`() {
        val store = kept()
        store.failClear = true
        installedCode = 2L
        assertNull("android_updater: the installed offer is not answered", updater(store).heldOffer())
        assertEquals("android_updater: told by the read", 1, dropped)
        updater(store).checker.check(false)
        assertEquals("android_updater: told by the check", 2, dropped)
    }

    @Test
    fun `a failed check tells nothing`() {
        status = 500
        assertTrue("android_updater: server error", updater(kept()).checker.check(false) is UpdateCheckResult.Failed)
        status = 200
        body = manifestText(versionCode = "3", signature = "\"\"")
        assertTrue("android_updater: unusable", updater(kept()).checker.check(false) is UpdateCheckResult.Failed)
        body = manifestText(versionCode = "1")
        installedName = { throw IllegalStateException("no name") }
        assertTrue("android_updater: no name", updater(kept()).checker.check(false) is UpdateCheckResult.Failed)
        assertEquals("android_updater: a failed check drops nothing", 0, dropped)
    }

    @Test
    fun `an offer that is made, saved or not, tells nothing`() {
        updater(FakeHeldOffers()).checker.check(false)
        val store = kept()
        store.failSave = true
        updater(store).checker.check(false)
        assertNull("android_updater: the offer that cannot be saved is not kept", store.kept)
        assertEquals("android_updater: the notice of this offer stays", 0, dropped)
    }

    @Test
    fun `a read that answers the offer, another address or a failed load tells nothing`() {
        val store = kept()
        val updater = updater(store)
        assertEquals("android_updater: the offer is answered", offered, updater.heldOffer())
        server = "https://host.test"
        assertNull("android_updater: another server", updater.heldOffer())
        store.failLoad = true
        assertNull("android_updater: the store cannot read", updater.heldOffer())
        assertEquals("android_updater: the offer is kept, so nothing is told", 0, dropped)
    }

    @Test
    fun `a callback that throws changes no answer`() {
        val fail: () -> Unit = { throw IllegalStateException("no notice") }
        installedCode = 2L
        assertNull("android_updater: the read answers null", updater(kept(), fail).heldOffer())
        val store = kept()
        assertEquals("android_updater: up to date", UpdateCheckResult.UpToDate("0.0.0.0"), updater(store, fail).checker.check(false))
        assertNull("android_updater: the offer is dropped all the same", store.kept)
    }

    /** True when another thread can read the kept offer while the callback runs, for one [act] on the updater. */
    private fun readableInsideCallback(act: (Updater) -> Unit): Boolean {
        var readable = false
        lateinit var built: Updater
        built = updater(kept()) {
            val read = CountDownLatch(1)
            thread(isDaemon = true) {
                built.heldOffer()
                read.countDown()
            }
            readable = read.await(2L, TimeUnit.SECONDS)
        }
        act(built)
        return readable
    }

    @Test
    fun `the callback runs outside the lock of the kept offer`() {
        installedCode = 2L
        assertTrue("android_updater: the lock is free after a check", readableInsideCallback { it.checker.check(false) })
        assertTrue("android_updater: the lock is free after a read", readableInsideCallback { it.heldOffer() })
    }
}
