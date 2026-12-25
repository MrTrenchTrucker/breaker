package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins which downloads may change the speech model in use: the two that LauncherEntry.kt asks for, by first run and by
 * Settings, and no other. The update from About and the voice phrases bring files and choose nothing. No JVM test can
 * build the launcher, so the rules read the real files without comments and literal text, and each has edited copies
 * that must break it.
 */
internal class SettingsDownloadSelectGateTest {
    private val launcher: String = "host/LauncherEntry.kt"
    private val about: String = "wiring/InfoScreensWiring.kt"
    private val answers: String = "wiring/ModelSelectWiring.kt"

    private val settingsCall: String =
        "onDownloadModelId = { id -> app.tileHost.requestDownload(id, selectOnDoneUnlessInUseReady(modelSelectWriterFor(app.settingsStore, app.compositionRoot.modelStore), modelReady::isReady, app.sessionSync::redrawHome)) },"

    private fun real(file: String): String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/$file")

    private fun settingsCalls(text: String): Int =
        AppSourceFiles.strip(text).code.replace(Regex("\\s+"), " ").split(settingsCall).size - 1

    /** The files that make a download's answer choose the model in use, the file that defines the answers left out. */
    private fun choosers(sources: Map<String, String>): Set<String> =
        sources.filterKeys { it != answers }
            .filterValues { Regex("\\bselectOnDone\\w*\\s*\\(").containsMatchIn(AppSourceFiles.strip(it).code) }.keys

    @Test
    fun `Settings gives its download the answer that asks for the model in use`() {
        val text = real(launcher)
        assertEquals("app: the call in LauncherEntry.kt", 1, settingsCalls(text))
        val edits = listOf(
            "requestDownload(id, selectOnDoneUnlessInUseReady(modelSelectWriterFor(app.settingsStore, app.compositionRoot.modelStore), modelReady::isReady, app.sessionSync::redrawHome))" to "requestDownload(id)",
            "modelReady::isReady, app.sessionSync::redrawHome" to "{ false }, app.sessionSync::redrawHome",
            "modelReady::isReady, app.sessionSync::redrawHome" to "modelReady::isReady, { }",
        )
        for ((old, new) in edits) {
            assertEquals("app: the text to change is there once: $old", 2, text.split(old).size)
            assertEquals("app: the edited copy was not caught: $new", 0, settingsCalls(text.replace(old, new)))
        }
    }

    @Test
    fun `no other download chooses the model in use`() {
        val sources = AppSourceFiles.mainKotlinSources()
        assertEquals("app: first run and Settings only", setOf(launcher), choosers(sources))
        val update = "app.tileHost.requestDownload(id, onFinished)"
        val text = sources.getValue(about)
        assertTrue("app: the update from About is there", update in text)
        assertFalse("app: it chooses nothing", about in choosers(sources))
        val edited = sources + (about to text.replace(update, "app.tileHost.requestDownload(id, selectOnDone(writer))"))
        assertEquals("app: an update that chooses is caught", setOf(launcher, about), choosers(edited))
    }
}
