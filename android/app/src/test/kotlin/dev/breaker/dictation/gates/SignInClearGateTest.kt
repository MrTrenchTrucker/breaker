package dev.breaker.dictation.gates

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.wiring.ClearMarkers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * D6: the session gate the sync worker drains through reads no session while the sign-in clear is
 * in flight, and reads the session once the marker clears. The gate was pulled out of the app
 * class into ClearMarkers.sessionGate so a behaviour test can reach it; a mutant that drops the
 * marker check turns the first test red. Plus the caller coverage: the only push callers in the
 * app are the gated drain and the disclosed sign-out push, and pullTrigger never runs in the app
 * because it rides inside the sync module push. The last test pins the app itself: the sync worker
 * must be built with the gated provider, so deleting the wrap in BreakerApp turns it red.
 */
internal class SignInClearGateTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("sign-in-clear-gate").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun aSession(): AuthSession =
        AuthSession("u1", "user", "token", UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L)

    @Test
    fun `the gate reads no session while the sign-in clear marker is set`() {
        val markers = ClearMarkers(dir)
        markers.setSignInClearMarker()
        assertNull("the gate must read no session mid-clear", markers.sessionGate { aSession() }())
    }

    @Test
    fun `the gate reads the session once the sign-in clear marker is cleared`() {
        val markers = ClearMarkers(dir)
        val session = aSession()
        assertSame(
            "the gate must read the session once the clear is done",
            session,
            markers.sessionGate { session }(),
        )
    }

    @Test
    fun `the only push callers in the app are the gated drain and the disclosed sign-out push`() {
        val sources = AppSourceFiles.mainKotlinSources()
        val pushCallers = sources
            .filterValues { AppSourceFiles.strip(it).code.contains("pushPending(") }
            .keys
            .toSortedSet()
        assertEquals(
            "the push callers must be exactly the gated drain and the sign-out push",
            sortedSetOf("BreakerApp.kt", "wiring/SyncWorker.kt"),
            pushCallers,
        )
        val drain = AppSourceFiles.strip(sources.getValue("wiring/SyncWorker.kt")).code
        assertTrue(
            "the drain push must sit behind the session gate",
            drain.contains("if (session == null) SyncReport(0, 0) else service.pushPending()"),
        )
        val signOut = AppSourceFiles.strip(sources.getValue("BreakerApp.kt")).code
        assertTrue(
            "the sign-out push must be the disclosed bounded push",
            signOut.contains("boundedPush({ syncService.pushPending() }, 5_000)"),
        )
        assertEquals(
            "pullTrigger must not run in the app; it rides inside the sync module push",
            0,
            sources.count { AppSourceFiles.strip(it.value).code.contains("pullTrigger") },
        )
    }

    @Test
    fun `the app builds the sync worker with the gated session provider`() {
        val appCode =
            AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerApp.kt")).code
        assertEquals(
            "the session gate wrap must be used exactly once in the app",
            1,
            Regex("""\bclearMarkers\.sessionGate\s*\{""").findAll(appCode).count(),
        )
        assertEquals(
            "the wrap must sit inside the buildSyncWorker call",
            1,
            Regex("""\bbuildSyncWorker\s*\([\s\S]*?\bclearMarkers\.sessionGate""").findAll(appCode).count(),
        )
        assertEquals(
            "the gated provider must read the addressed session",
            1,
            Regex("""\bclearMarkers\.sessionGate\s*\{\s*compositionRoot\.addressedSession\(\)\?\.session\s*\}""").findAll(appCode).count(),
        )
    }
}