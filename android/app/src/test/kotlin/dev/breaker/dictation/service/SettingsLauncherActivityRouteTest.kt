package dev.breaker.dictation.service

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The launcher activity route handling, checked on its source. */
class SettingsLauncherActivityRouteTest {

    private fun flat(text: String): String = text.replace(Regex("""\s+"""), "")

    @Test
    fun `the source declares the ROUTE_ABOUT branch`() {
        val code: String = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")).code
        // The ROUTE_ABOUT branch must be present
        assertTrue(
            "app: SettingsLauncherActivity must handle ROUTE_ABOUT",
            Regex("""ROUTE_ABOUT""").containsMatchIn(code),
        )
        // It must call infoScreens.openAbout
        assertTrue(
            "app: SettingsLauncherActivity ROUTE_ABOUT branch must call infoScreens.openAbout",
            Regex("""infoScreens\.openAbout\(\)""").containsMatchIn(code),
        )
    }

    @Test
    fun `the ROUTE_ABOUT branch opens About on a fresh create when the route extra equals ROUTE_ABOUT`() {
        val code: String = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")).code
        val branch: String = "savedInstanceState==null&&intent?.getStringExtra(NotificationRoute.EXTRA_ROUTE)==NotificationRoute.ROUTE_ABOUT){infoScreens.openAbout()}"
        assertTrue(
            "app: SettingsLauncherActivity must open About inside the ROUTE_ABOUT branch",
            flat(code).contains(branch),
        )

        // NOT-EQUAL: the route check compares with != so the branch no longer opens About.
        val notEqual = flat(code).replace(
            "EXTRA_ROUTE)==NotificationRoute.ROUTE_ABOUT){",
            "EXTRA_ROUTE)!=NotificationRoute.ROUTE_ABOUT){",
        )
        assertFalse("mutant compares the route with != and must not keep the branch",
            flat(notEqual).contains(branch))

        // EMPTY-BRANCH: the openAbout call is removed from the branch.
        val emptied = flat(code).replace(
            "ROUTE_ABOUT){infoScreens.openAbout()}",
            "ROUTE_ABOUT){}",
        )
        assertFalse("mutant removes the openAbout call and must not keep the branch",
            flat(emptied).contains(branch))

        // GUARD-REMOVED: the savedInstanceState == null guard is deleted, so a re-created activity opens About again.
        val unguarded = flat(code).replace(
            "savedInstanceState==null&&",
            "",
        )
        assertFalse("mutant drops the savedInstanceState guard and must not keep the branch",
            flat(unguarded).contains(branch))
    }

    @Test
    fun `the ROUTE_ABOUT branch is after the ROUTE_MODEL branch`() {
        val code: String = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")).code
        val modelIdx = code.indexOf("ROUTE_MODEL")
        val aboutIdx = code.indexOf("ROUTE_ABOUT")
        assertTrue(
            "app: ROUTE_ABOUT branch must appear after ROUTE_MODEL branch",
            modelIdx >= 0 && aboutIdx > modelIdx,
        )
    }
}
