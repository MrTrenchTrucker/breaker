package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.http.BytesReply
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterBuildTest {

    /** The app's time store as a test sees it: the last check time is set by the test, and every record is kept. */
    private class BuildTimes(var lastCheck: Long? = null) : UpdateTimes {
        val checkRecords = ArrayList<Long>()
        val updateRecords = ArrayList<Long>()

        override fun lastCheckAtMs(): Long? = lastCheck

        override fun recordCheckAtMs(atMs: Long) {
            checkRecords.add(atMs)
        }

        override fun recordUpdateAtMs(atMs: Long) {
            updateRecords.add(atMs)
        }
    }

    /** A time store that throws on every read and write, as a broken store does. */
    private class ThrowingTimes : UpdateTimes {
        override fun lastCheckAtMs(): Long? = throw IllegalStateException("the store cannot read")

        override fun recordCheckAtMs(atMs: Long) = throw IllegalStateException("the store cannot write")

        override fun recordUpdateAtMs(atMs: Long) = throw IllegalStateException("the store cannot write")
    }

    /** A time store that round-trips: a record becomes the last check time, as the app's store does. */
    private class RoundTripTimes(var lastCheck: Long? = null) : UpdateTimes {
        val checkRecords = ArrayList<Long>()

        override fun lastCheckAtMs(): Long? = lastCheck

        override fun recordCheckAtMs(atMs: Long) {
            lastCheck = atMs
            checkRecords.add(atMs)
        }

        override fun recordUpdateAtMs(atMs: Long) {}
    }

    private val folder: File = Files.createTempDirectory("updaterbuild").toFile()
    private val nowValue = 5_000L

    private fun config(
        transport: FakeTransport,
        times: UpdateTimes,
        scheduler: FakeTimerScheduler,
        installedCode: Long = 1L,
        installedName: String = "0.1.0-debug",
        admin: Boolean = false,
        onUpdateAvailable: (ReleaseInfo) -> Unit = { },
        nowMs: () -> Long = { nowValue },
    ): UpdaterConfig = UpdaterConfig(
        transport = transport,
        serverUrl = { "https://host.test" },
        apkFolder = { folder },
        pinnedKeys = emptyList(),
        isAdmin = { admin },
        installedVersionCode = { installedCode },
        installedVersionName = { installedName },
        installer = FakeApkInstaller { InstallResult.Started },
        times = times,
        nowMs = nowMs,
        scheduler = scheduler,
        onInstallResult = { },
        onUpdateAvailable = onUpdateAvailable,
    )

    private fun manifestAnswer(version: String, versionCode: String): FakeTransport =
        FakeTransport { BytesReply(200, bytesOf(manifestText(version = version, versionCode = versionCode))) }

    @Test
    fun `the automatic check answers available with the manifest version`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val updater = buildUpdater(config(transport, BuildTimes(), FakeTimerScheduler()))
        val result = updater.checker.check(false)
        assertTrue("android_updater: an available answer", result is UpdateCheckResult.Available)
        assertEquals(
            "android_updater: the manifest version",
            "0.0.0.1",
            (result as UpdateCheckResult.Available).release.version,
        )
    }

    @Test
    fun `the check time is recorded after the automatic check`() {
        val times = BuildTimes()
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        updater.checker.check(false)
        assertEquals("android_updater: the check time", listOf(nowValue), times.checkRecords)
    }

    @Test
    fun `a recent check time makes the automatic check answer null and send nothing`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val updater = buildUpdater(config(transport, BuildTimes(lastCheck = nowValue - 1_000L), FakeTimerScheduler()))
        assertNull("android_updater: not due and not forced", updater.checker.check(false))
        assertEquals("android_updater: no request", 0, transport.sent.size)
    }

    @Test
    fun `a forced check by a non-admin is not forced and answers null when not due`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val updater = buildUpdater(
            config(transport, BuildTimes(lastCheck = nowValue - 1_000L), FakeTimerScheduler(), admin = false),
        )
        assertNull("android_updater: a non-admin force is not forced", updater.checker.check(true))
        assertEquals("android_updater: no request", 0, transport.sent.size)
    }

    @Test
    fun `a forced check by an admin runs even when not due`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val updater = buildUpdater(
            config(transport, BuildTimes(lastCheck = nowValue - 1_000L), FakeTimerScheduler(), admin = true),
        )
        val result = updater.checker.check(true)
        assertTrue("android_updater: an available answer", result is UpdateCheckResult.Available)
        assertEquals("android_updater: one request", 1, transport.sent.size)
    }

    @Test
    fun `a non-admin checkNow runs the immediate check when not due and never answers null`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val times = BuildTimes(lastCheck = nowValue - 1_000L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler(), admin = false))
        val result: UpdateCheckResult = updater.immediate.checkNow()
        assertTrue("android_updater: the immediate check answers", result is UpdateCheckResult.Available)
        assertEquals("android_updater: the immediate check ran one request", 1, transport.sent.size)
        assertEquals("android_updater: the immediate check records no time", 0, times.checkRecords.size)
    }

    @Test
    fun `a checkNow whose fetch throws answers the unfinished failure and never null`() {
        val transport = FakeTransport { throw IllegalStateException("the fetch threw") }
        val updater = buildUpdater(config(transport, BuildTimes(), FakeTimerScheduler()))
        val result = updater.immediate.checkNow()
        assertEquals(
            "android_updater: the unfinished failure",
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED),
            result,
        )
    }

    @Test
    fun `the immediate check swallows a throwing step and never answers null`() {
        val times = BuildTimes()
        val entry = ImmediateUpdateCheck(
            runCheck = { throw IllegalStateException("the step threw") },
            times = times,
            nowMs = { nowValue },
        )
        val result = entry.checkNow()
        assertEquals(
            "android_updater: the unfinished failure",
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED),
            result,
        )
        assertEquals("android_updater: the swallowing step records no time", 0, times.checkRecords.size)
    }

    @Test
    fun `a forced check stays gated while the immediate check runs for every account`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val updater = buildUpdater(
            config(transport, BuildTimes(lastCheck = nowValue - 1_000L), FakeTimerScheduler(), admin = false),
        )
        assertNull("android_updater: a non-admin force is not forced", updater.checker.check(true))
        assertEquals("android_updater: the gated check sent nothing", 0, transport.sent.size)
        assertTrue("android_updater: the immediate check answers", updater.immediate.checkNow() is UpdateCheckResult.Available)
        assertEquals("android_updater: the immediate check sent one request", 1, transport.sent.size)
    }

    @Test
    fun `the on-open throttled check runs nothing within ten minutes of the last check`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val times = BuildTimes(lastCheck = nowValue - 60_000L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        assertNull("android_updater: a check one minute ago throttles the on-open check", updater.immediate.checkNowThrottled())
        assertEquals("android_updater: the throttled call sent nothing", 0, transport.sent.size)
        assertEquals("android_updater: the throttled call recorded nothing", 0, times.checkRecords.size)
    }

    @Test
    fun `the on-open throttled check runs once the window passes and records the time`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val times = RoundTripTimes(lastCheck = nowValue - 600_000L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        val result = updater.immediate.checkNowThrottled()
        assertTrue("android_updater: the window has passed and the check answers", result is UpdateCheckResult.Available)
        assertEquals("android_updater: the throttled check ran one request", 1, transport.sent.size)
        assertEquals("android_updater: the throttled check recorded the time", listOf(nowValue), times.checkRecords)
        assertNull("android_updater: a second call inside the new window runs nothing", updater.immediate.checkNowThrottled())
        assertEquals("android_updater: the second call sent nothing", 1, transport.sent.size)
    }

    @Test
    fun `a throwing on-open check suppresses the next ten minutes`() {
        val transport = FakeTransport { throw IllegalStateException("the fetch threw") }
        val times = RoundTripTimes(lastCheck = nowValue - 600_001L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        val result = updater.immediate.checkNowThrottled()
        assertEquals("android_updater: the unfinished failure", UpdateCheckResult.Failed(CheckReasons.UNFINISHED), result)
        // The throttle's own on-open slot holds the call time after a failed check; the shared time is not written.
        assertEquals("android_updater: the throwing check set the throttle's own record", nowValue, updater.immediate.lastOpenAttemptMs)
        assertNull("android_updater: the next call inside the window runs nothing", updater.immediate.checkNowThrottled())
        assertEquals("android_updater: the throttled call sent nothing more", 1, transport.sent.size)
    }

    @Test
    fun `a throttled check whose clock or store throws answers the unfinished failure`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val badClock = buildUpdater(
            config(transport, BuildTimes(), FakeTimerScheduler(), nowMs = { throw IllegalStateException("no clock") }),
        )
        assertEquals(
            "android_updater: the clock failure",
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED),
            badClock.immediate.checkNowThrottled(),
        )
        assertEquals("android_updater: the bad clock sent nothing", 0, transport.sent.size)
        val badStoreUpdater = buildUpdater(config(transport, ThrowingTimes(), FakeTimerScheduler()))
        assertEquals(
            "android_updater: the store failure",
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED),
            badStoreUpdater.immediate.checkNowThrottled(),
        )
        assertEquals("android_updater: the bad store sent nothing", 0, transport.sent.size)
    }

    @Test
    fun `start runs one check and schedules the daily wait`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val scheduler = FakeTimerScheduler()
        val updater = buildUpdater(config(transport, BuildTimes(), scheduler))
        updater.start()
        assertEquals("android_updater: one request", 1, transport.sent.size)
        assertEquals("android_updater: one pending wait", 1, scheduler.pendingWaits().size)
        assertEquals(
            "android_updater: the daily wait",
            UpdateTimerDelays.DAILY_MS,
            scheduler.pendingWaits()[0].delayMs,
        )
    }

    @Test
    fun `a rollback shaped offer is an ordinary update`() {
        val transport = manifestAnswer(version = "\"1.2.3.4\"", versionCode = "6")
        val updater = buildUpdater(config(transport, BuildTimes(), FakeTimerScheduler(), installedCode = 5L, installedName = "1.2.3.5"))
        val expected = ReleaseInfo("1.2.3.4", "https://example.test/app.apk", "aaaa", "bbbb", "Latest release")
        assertEquals(
            "android_updater: the older name under a higher code is available",
            UpdateCheckResult.Available(expected),
            updater.checker.check(false),
        )
    }

    @Test
    fun `a non-admin forced check runs the daily rule only`() {
        val dueTransport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val dueTimes = BuildTimes(lastCheck = nowValue - 86_400_001L)
        val due = buildUpdater(config(dueTransport, dueTimes, FakeTimerScheduler(), admin = false))
        assertTrue("android_updater: a due day runs the check", due.checker.check(true) is UpdateCheckResult.Available)
        assertEquals("android_updater: one request when due", 1, dueTransport.sent.size)
        assertEquals("android_updater: the check time is recorded", listOf(nowValue), dueTimes.checkRecords)

        val recentTransport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val recentTimes = BuildTimes(lastCheck = nowValue - 1_000L)
        val recent = buildUpdater(config(recentTransport, recentTimes, FakeTimerScheduler(), admin = false))
        assertNull("android_updater: a recent check is not forced", recent.checker.check(true))
        assertEquals("android_updater: no request when not due", 0, recentTransport.sent.size)
        assertEquals("android_updater: no time recorded when not due", 0, recentTimes.checkRecords.size)
    }

    @Test
    fun `stop drops the waiting task so a late run checks nothing`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val scheduler = FakeTimerScheduler()
        val updater = buildUpdater(config(transport, BuildTimes(), scheduler))
        updater.start()
        updater.stop()
        assertEquals("android_updater: no pending wait after stop", 0, scheduler.pendingWaits().size)
        scheduler.fire(0)
        assertEquals("android_updater: no request after the late run", 1, transport.sent.size)
        assertEquals("android_updater: nothing scheduled after the late run", 1, scheduler.waits.size)
    }

    @Test
    fun `callback wired through config to ScheduledUpdateCheck`() {
        val callbackCalls = ArrayList<ReleaseInfo>()
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val times = BuildTimes()
        val scheduler = FakeTimerScheduler()
        val updater = buildUpdater(config(transport, times, scheduler, onUpdateAvailable = { release -> callbackCalls.add(release) }))
        updater.start()
        assertEquals("android_updater: callback called once on available", 1, callbackCalls.size)
        assertEquals("android_updater: callback receives the release", "0.0.0.1", callbackCalls[0].version)
    }

    @Test
    fun `the throttle window is ten minutes and nine minutes is inside while ten minutes is due`() {
        // Nine minutes since the last check: within the ten-minute window, so the
        // throttled check answers null and sends nothing. A nine-minute window bug would
        // run here, so this test fails if the window is wrong.
        val nineTransport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val nineTimes = RoundTripTimes(lastCheck = nowValue - 540_000L)
        val nine = buildUpdater(config(nineTransport, nineTimes, FakeTimerScheduler()))
        assertNull("android_updater: nine minutes is inside the window", nine.immediate.checkNowThrottled())
        assertEquals("android_updater: nine minutes sent nothing", 0, nineTransport.sent.size)

        // Ten minutes since the last check: the window has passed, so it runs.
        val tenTransport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val tenTimes = RoundTripTimes(lastCheck = nowValue - 600_000L)
        val ten = buildUpdater(config(tenTransport, tenTimes, FakeTimerScheduler()))
        assertTrue("android_updater: ten minutes is due", ten.immediate.checkNowThrottled() is UpdateCheckResult.Available)
        assertEquals("android_updater: ten minutes sent one request", 1, tenTransport.sent.size)
    }

    @Test
    fun `the throttle records the time before the check runs`() {
        val times = RoundTripTimes(lastCheck = nowValue - 600_001L)
        lateinit var immediate: ImmediateUpdateCheck
        val transport = FakeTransport {
            // The record must be in place before the network call happens. If the
            // throttle recorded after running, this assertion fails and the check would not
            // report an available answer. The observed record is the throttle's own on-open slot.
            assertEquals(
                "android_updater: the throttle's own record is set before the request",
                nowValue,
                immediate.lastOpenAttemptMs,
            )
            BytesReply(200, bytesOf(manifestText()))
        }
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        immediate = updater.immediate
        val result = updater.immediate.checkNowThrottled()
        assertTrue("android_updater: the check ran and answered", result is UpdateCheckResult.Available)
        assertEquals("android_updater: recorded once, after the answer", listOf(nowValue), times.checkRecords)
    }

    @Test
    fun `a failed on-open check leaves the daily check due`() {
        val transport = FakeTransport { BytesReply(500, bytesOf(manifestText())) }
        val earlier = nowValue - 86_400_001L
        val times = RoundTripTimes(lastCheck = earlier)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        assertEquals(
            "android_updater: the failed on-open check answers the server failure",
            UpdateCheckResult.Failed(CheckReasons.SERVER_ERROR),
            updater.immediate.checkNowThrottled(),
        )
        assertEquals("android_updater: the daily check time is unchanged", earlier, times.lastCheck)
        assertEquals(
            "android_updater: the daily check runs after the failed on-open check",
            UpdateCheckResult.Failed(CheckReasons.SERVER_ERROR),
            updater.checker.check(false),
        )
        assertEquals("android_updater: one request on open and one daily", 2, transport.sent.size)
    }

    @Test
    fun `a successful on-open check moves the daily check time to the check time`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText())) }
        val times = RoundTripTimes(lastCheck = nowValue - 600_001L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        assertTrue(
            "android_updater: the successful on-open check answers",
            updater.immediate.checkNowThrottled() is UpdateCheckResult.Available,
        )
        assertEquals("android_updater: the daily check time is the check time", nowValue, times.lastCheck)
    }

    @Test
    fun `a second on-open check inside the window after a failed one runs nothing`() {
        val transport = FakeTransport { BytesReply(500, bytesOf(manifestText())) }
        val times = RoundTripTimes(lastCheck = nowValue - 600_001L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        updater.immediate.checkNowThrottled()
        assertNull(
            "android_updater: the second on-open call inside the window answers null",
            updater.immediate.checkNowThrottled(),
        )
        assertEquals("android_updater: the second on-open call sent nothing", 1, transport.sent.size)
    }

    @Test
    fun `an up-to-date on-open check moves the daily check time to the check time`() {
        val transport = FakeTransport { BytesReply(200, bytesOf(manifestText(versionCode = "1"))) }
        val times = RoundTripTimes(lastCheck = nowValue - 600_001L)
        val updater = buildUpdater(config(transport, times, FakeTimerScheduler()))
        assertTrue(
            "android_updater: the up-to-date on-open check answers up to date",
            updater.immediate.checkNowThrottled() is UpdateCheckResult.UpToDate,
        )
        assertEquals("android_updater: the shared last-check time is the check time", nowValue, times.lastCheck)
    }
}
