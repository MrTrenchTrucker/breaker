package dev.breaker.dictation.wiring

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About screen's version line, pinned as text: the About call passes the installed version name and long
 * code, read from the package info through AppUpdater, to the view. The wiring needs an Activity, so no JVM
 * test builds it; these checks read the source files.
 */
class AboutVersionWiringTest {

    /** The source of a wiring file, read from the app module. */
    private fun sourceOf(name: String): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/wiring/$name")
        assertTrue("the wiring source was not found at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    @Test
    fun `the about call passes the installed name and code to the view`() {
        val wiring = sourceOf("InfoScreensWiring.kt")
        assertTrue("the About call must read the installed build once", wiring.contains("val build = aboutInstalledBuild()"))
        assertTrue(
            "the About call must pass the name and the code of the installed build",
            wiring.contains("createAboutView(activity, settings, ModelCatalog.all().mapNotNull { it.notice }, build?.name, build?.code)"),
        )
    }

    @Test
    fun `the wiring takes the installed build from the updater object`() {
        assertTrue(
            "infoScreensFor must give the wiring the installed build from AppUpdater",
            sourceOf("InfoScreensWiring.kt").contains("{ AppUpdater.installedBuild(app) }"),
        )
    }

    @Test
    fun `the installed build takes the name and the long code from the package info`() {
        assertTrue(
            "installedBuild must read the name and the long code of the same package info, and be null without a name",
            sourceOf("AppUpdater.kt").contains("info.versionName?.let { InstalledBuild(it, info.longVersionCode) }"),
        )
    }
}
