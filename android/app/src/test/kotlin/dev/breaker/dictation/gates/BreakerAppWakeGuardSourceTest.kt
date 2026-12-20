package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wake guard's order and its disk calls, read as text: BreakerApp checks the marker first in onCreate,
 * WakeGuard syncs and deletes the marker file, WakeListening writes the marker before the spotter start, and the
 * launcher deletes the notice file only after it has shown the notice.
 */
class BreakerAppWakeGuardSourceTest {

    private val app: String = "kotlin/dev/breaker/dictation/BreakerApp.kt"
    private val guardFile: String = "kotlin/dev/breaker/dictation/wiring/WakeGuard.kt"
    private val listening: String = "kotlin/dev/breaker/dictation/wiring/WakeListening.kt"
    private val launcher: String = "kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt"
    private val startFile: String = "kotlin/dev/breaker/dictation/wiring/WakeStart.kt"
    private val holdFile: String = "kotlin/dev/breaker/dictation/host/ServiceRefusalNotice.kt"

    @Test
    fun `BreakerApp starts the wake guard after super onCreate and the start-up purge and before every arming statement`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile(app)).code
        val create = code.indexOf("override fun onCreate()")
        val superCall = code.indexOf("super.onCreate()", create)
        val purge = code.indexOf("scheduleAppStartPurge(", create)
        val guard = code.indexOf("startWakeGuard(this, ")
        assertTrue("app: onCreate must exist", create >= 0)
        assertTrue("app: the wake guard must run in onCreate", guard > create)
        assertTrue("app: super.onCreate() must come before the wake guard", superCall in create until guard)
        assertTrue("app: the start-up purge must come between super.onCreate() and the wake guard", purge in superCall until guard)
        // Tolerant of both trees: the pack tree adds attachBaseContext, the base tree does not. When it exists it
        // must come before onCreate, so the guard, which is inside onCreate, is never inside it.
        val attach = code.indexOf("override fun attachBaseContext(")
        if (attach >= 0) assertTrue("app: attachBaseContext must come before onCreate", attach < create)
        for (arming in listOf("dictationServiceController.setStateObserver {", "syncWorker.onStart()", "AppUpdater.start(")) {
            val at = code.indexOf(arming)
            assertTrue("app: $arming must exist in onCreate for the order check", at > create)
            assertTrue("app: the wake guard must run before $arming", guard < at)
        }
    }

    @Test
    fun `the statements before the wake guard call in onCreate do not arm listening or read the Voice setting`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile(app)).code
        val superCall = code.indexOf("super.onCreate()", code.indexOf("override fun onCreate()"))
        val guard = code.indexOf("startWakeGuard(this, ")
        val before = code.substring(superCall + "super.onCreate()".length, guard)
        for (token in listOf(
            "wakeListening",
            "WakeListening",
            "startListening",
            "armAtStart",
            "ArmedSwitch",
            "settingsStore",
            "setStateObserver",
            "KeywordHost",
            "TileHost",
            "WakeMarkerSlot",
        )) {
            assertFalse("app: nothing before the wake guard call may use $token", before.contains(token))
        }
    }

    @Test
    fun `the wake guard checks the marker, then registers it, and the marker file is synced and deleted`() {
        val start = AppSourceFiles.strip(AppSourceFiles.mainFile(startFile)).code
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile(guardFile)).code
        val check = start.indexOf("guard.checkAtStart()")
        val register = start.indexOf("WakeMarkerSlot.current = guard")
        assertTrue("app: startWakeGuard must check the marker", check >= 0)
        assertTrue("app: the marker must be registered after the check", check < register)
        assertTrue("app: markPending must sync the marker to disk", code.contains("fd.sync()"))
        assertTrue("app: markSurvived must delete the marker", code.contains("delete()"))
        assertTrue("app: the marker name is the constant", code.contains("WAKE_INIT_MARKER"))
    }

    @Test
    fun `WakeListening writes the marker before the spotter start and clears it in a finally`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile(listening)).code
        val pending = code.indexOf("marker().markPending()")
        val start = code.indexOf("handler.startIdle")
        assertTrue("app: markPending must come before handler.startIdle", pending >= 0 && pending < start)
        assertTrue("app: the start must clear the marker in a finally", code.contains("finally"))
    }

    @Test
    fun `the refusal hold runs the notice hand-off when take returns the sentence and before the launcher shows it`() {
        val hold = AppSourceFiles.strip(AppSourceFiles.mainFile(holdFile)).code
        val take = hold.indexOf("fun take()")
        val handOff = hold.indexOf("after?.invoke()")
        assertTrue("app: the hold must have take", take >= 0)
        assertTrue("app: take must run the hand-off", handOff > take)
        val start = AppSourceFiles.strip(AppSourceFiles.mainFile(startFile)).code
        assertTrue("app: the guard start must restore the held notice through WakeNotice.restore", start.contains("WakeNotice.restore(app.filesDir, app.refusalHold)"))
        val launcherCode = AppSourceFiles.strip(AppSourceFiles.mainFile(launcher)).code
        assertTrue("app: the launcher must take the hold before it shows the line", launcherCode.indexOf("app.refusalHold.take()") < launcherCode.indexOf("showLine(refusal)"))
    }
}
