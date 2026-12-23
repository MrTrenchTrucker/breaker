package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.http.BytesReply
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kept offer of a built updater: what saves it, what drops it, and what [Updater.heldOffer] answers. */
class HeldOfferTest {

    private val offered = ReleaseInfo("0.0.0.1", "https://example.test/app.apk", "aaaa", "bbbb", "Latest release")

    private var status = 200
    private var body = manifestText()
    private var server: () -> String = { "https://example.test" }
    private var installedCode: () -> Long = { 1L }
    private var installedName: () -> String = { "0.0.0.0" }

    private fun config(
        store: HeldOfferStore,
        admin: Boolean = false,
        onUpdateAvailable: (ReleaseInfo) -> Unit = { },
    ): UpdaterConfig = UpdaterConfig(
        transport = FakeTransport { BytesReply(status, bytesOf(body)) },
        serverUrl = { server() },
        apkFolder = { File("unused") },
        pinnedKeys = emptyList(),
        isAdmin = { admin },
        installedVersionCode = { installedCode() },
        installedVersionName = { installedName() },
        installer = FakeApkInstaller { InstallResult.Started },
        times = NeverCheckedTimes(),
        nowMs = { 5_000L },
        scheduler = FakeTimerScheduler(),
        onInstallResult = { },
        onUpdateAvailable = onUpdateAvailable,
        heldOffers = store,
    )

    private fun updater(store: HeldOfferStore): Updater = buildUpdater(config(store))

    @Test
    fun `a second updater over the same store answers the kept release with no check`() {
        val store = FakeHeldOffers()
        updater(store).checker.check(false)
        assertEquals("android_updater: the kept release after a restart", offered, updater(store).heldOffer())
    }

    @Test
    fun `nothing kept answers null`() {
        assertNull("android_updater: nothing kept", updater(FakeHeldOffers()).heldOffer())
    }

    @Test
    fun `the daily and the forced check save the offer before the notice callback runs`() {
        for (force in listOf(false, true)) {
            val store = FakeHeldOffers()
            val seen = ArrayList<HeldOffer?>()
            val updater = buildUpdater(config(store, admin = force, onUpdateAvailable = { seen.add(store.kept) }))
            updater.checker.check(force)
            assertEquals("android_updater: kept before the notice, force $force", listOf<HeldOffer?>(HeldOffer(offered, 2L)), seen)
        }
    }

    @Test
    fun `the on-open check and the immediate check save the offer`() {
        val onOpen = FakeHeldOffers()
        updater(onOpen).immediate.checkNowThrottled()
        assertEquals("android_updater: kept by the on-open check", HeldOffer(offered, 2L), onOpen.kept)
        val immediate = FakeHeldOffers()
        updater(immediate).immediate.checkNow()
        assertEquals("android_updater: kept by the immediate check", HeldOffer(offered, 2L), immediate.kept)
    }

    @Test
    fun `a newer offer replaces the one before it`() {
        val store = FakeHeldOffers()
        val updater = updater(store)
        updater.checker.check(false)
        body = manifestText(version = "\"0.0.0.2\"", versionCode = "3")
        updater.checker.check(false)
        assertEquals("android_updater: the newer code is kept", 3L, store.kept?.versionCode)
        assertEquals("android_updater: the newer release is answered", "0.0.0.2", updater.heldOffer()?.version)
    }

    @Test
    fun `an up to date check drops the kept offer`() {
        val notNewer = FakeHeldOffers(HeldOffer(offered, 2L))
        body = manifestText(versionCode = "1")
        assertTrue("android_updater: not newer", updater(notNewer).checker.check(false) is UpdateCheckResult.UpToDate)
        assertNull("android_updater: dropped when nothing newer is offered", notNewer.kept)

        val noRelease = FakeHeldOffers(HeldOffer(offered, 2L))
        status = 404
        body = NOT_FOUND_TEXT
        assertTrue("android_updater: no release", updater(noRelease).checker.check(false) is UpdateCheckResult.UpToDate)
        assertNull("android_updater: dropped when the server has no release", noRelease.kept)
    }

    @Test
    fun `a failed check keeps the offer`() {
        val kept = HeldOffer(offered, 2L)
        val store = FakeHeldOffers(kept)
        status = 500
        assertTrue("android_updater: server error", updater(store).checker.check(false) is UpdateCheckResult.Failed)
        assertEquals("android_updater: kept after a server error", kept, store.kept)
        status = 200
        body = manifestText(versionCode = "3", signature = "\"\"")
        assertTrue("android_updater: unusable", updater(store).checker.check(false) is UpdateCheckResult.Failed)
        assertEquals("android_updater: kept after an unusable manifest", kept, store.kept)
        body = manifestText(versionCode = "1")
        installedName = { throw IllegalStateException("no name") }
        assertTrue("android_updater: no name", updater(store).checker.check(false) is UpdateCheckResult.Failed)
        assertEquals("android_updater: kept when the up to date answer cannot be made", kept, store.kept)
    }

    @Test
    fun `an installed code that is equal or higher answers null and drops the offer`() {
        for (installed in listOf(2L, 3L)) {
            val store = FakeHeldOffers(HeldOffer(offered, 2L))
            installedCode = { installed }
            assertNull("android_updater: installed code $installed", updater(store).heldOffer())
            assertNull("android_updater: dropped at installed code $installed", store.kept)
        }
    }

    @Test
    fun `an offer from an address that is not the configured server answers null and stays kept`() {
        val kept = HeldOffer(offered, 2L)
        val store = FakeHeldOffers(kept)
        val updater = updater(store)
        for (other in listOf("https://host.test", "http://example.test", "https://example.test:8443", "")) {
            server = { other }
            assertNull("android_updater: the configured server is '$other'", updater.heldOffer())
            assertEquals("android_updater: kept while the server is '$other'", kept, store.kept)
        }
        server = { "https://example.test/" }
        assertEquals("android_updater: answered for its own server", offered, updater.heldOffer())
    }

    @Test
    fun `a store that throws on save or clear changes no check answer`() {
        val store = FakeHeldOffers()
        store.failSave = true
        store.failClear = true
        val updater = updater(store)
        assertEquals("android_updater: available", UpdateCheckResult.Available(offered), updater.checker.check(false))
        body = manifestText(versionCode = "1")
        assertEquals("android_updater: up to date", UpdateCheckResult.UpToDate("0.0.0.0"), updater.checker.check(false))
    }

    @Test
    fun `an offer that cannot be saved drops the one before it`() {
        val store = FakeHeldOffers(HeldOffer(offered, 2L))
        store.failSave = true
        body = manifestText(version = "\"0.0.0.2\"", versionCode = "3")
        updater(store).checker.check(false)
        assertNull("android_updater: the replaced offer is not given back", store.kept)
    }

    @Test
    fun `a read that throws answers null and keeps the offer`() {
        val kept = HeldOffer(offered, 2L)
        val store = FakeHeldOffers(kept)
        val updater = updater(store)
        store.failLoad = true
        assertNull("android_updater: the store cannot read", updater.heldOffer())
        store.failLoad = false
        installedCode = { throw IllegalStateException("no package") }
        assertNull("android_updater: the installed code cannot be read", updater.heldOffer())
        installedCode = { 1L }
        server = { throw IllegalStateException("no address") }
        assertNull("android_updater: the server address cannot be read", updater.heldOffer())
        assertEquals("android_updater: the offer is kept", kept, store.kept)
    }

    @Test
    fun `an installed offer that cannot be dropped answers null`() {
        val store = FakeHeldOffers(HeldOffer(offered, 2L))
        store.failClear = true
        installedCode = { 2L }
        assertNull("android_updater: the store cannot clear", updater(store).heldOffer())
    }

    /** A config that names no store, as a caller that keeps nothing between processes writes it. */
    private fun configWithoutStore(): UpdaterConfig = UpdaterConfig(
        transport = FakeTransport { BytesReply(status, bytesOf(body)) },
        serverUrl = { server() },
        apkFolder = { File("unused") },
        pinnedKeys = emptyList(),
        isAdmin = { false },
        installedVersionCode = { installedCode() },
        installedVersionName = { installedName() },
        installer = FakeApkInstaller { InstallResult.Started },
        times = NeverCheckedTimes(),
        nowMs = { 5_000L },
        scheduler = FakeTimerScheduler(),
        onInstallResult = { },
        onUpdateAvailable = { },
    )

    @Test
    fun `a config with no store keeps the offer in memory for its own updater only`() {
        val first = buildUpdater(configWithoutStore())
        first.checker.check(false)
        assertEquals("android_updater: kept in memory", offered, first.heldOffer())
        assertNull("android_updater: another updater has nothing", buildUpdater(configWithoutStore()).heldOffer())
    }

    @Test
    fun `an updater made with no held offer function answers null`() {
        val built = updater(FakeHeldOffers(HeldOffer(offered, 2L)))
        val plain = Updater(checker = built.checker, immediate = built.immediate, start = built.start, stop = built.stop)
        assertNull("android_updater: no function given", plain.heldOffer())
    }

    @Test
    fun `a save waits until a read of the kept offer has finished`() {
        val loading = CountDownLatch(1)
        val saving = CountDownLatch(1)
        var overlapped = true
        val store = object : HeldOfferStore {
            override fun load(): HeldOffer? {
                loading.countDown()
                overlapped = saving.await(300L, TimeUnit.MILLISECONDS)
                return null
            }

            override fun save(offer: HeldOffer) {
                saving.countDown()
            }

            override fun clear() {
            }
        }
        val updater = updater(store)
        val checker = thread(isDaemon = true) {
            loading.await(5L, TimeUnit.SECONDS)
            updater.checker.check(false)
        }
        updater.heldOffer()
        checker.join(5_000L)
        assertFalse("android_updater: a save ran inside a load", overlapped)
        assertEquals("android_updater: the save ran after the load", 0L, saving.count)
    }
}
