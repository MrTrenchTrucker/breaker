package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The wake listening switch (issue #16, F10) is stored with the other settings: it is off on a fresh install and
 * in a file written before it existed, it survives a new store instance, it is written under its own key, and a
 * damaged value costs it its default and nothing else.
 */
class SettingsWakeListeningTest : SettingsFileStoreTestBase() {

    private fun fileWithText(lines: List<String>): File =
        newFile().apply { writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8) }

    @Test
    fun `a fresh install has wake listening off`() {
        assertFalse("settings: wake listening must be off by default", AppSettings().wakeListening)
        assertFalse("settings: a missing file must load wake listening as off", store(newFile()).load().wakeListening)
    }

    @Test
    fun `a file written before the switch existed loads it as off and keeps the other keys`() {
        val loaded = store(fileWithText(listOf("mode=SERVER", "formatting_enabled=false", "preload_model=false"))).load()
        assertFalse("settings: a file without the key must load wake listening as off", loaded.wakeListening)
        assertEquals("settings: mode", SttMode.SERVER, loaded.mode)
        assertFalse("settings: formatting", loaded.formattingEnabled)
    }

    @Test
    fun `the switch survives a save and a new store over the same file`() {
        val file = newFile()
        store(file).save(validSettings().copy(wakeListening = true))
        assertTrue("settings: wake listening on did not survive a new store", store(file).load().wakeListening)
        store(file).save(validSettings().copy(wakeListening = false))
        assertFalse("settings: wake listening did not come back off", store(file).load().wakeListening)
    }

    @Test
    fun `the saved file carries the key wake_listening`() {
        val file = newFile()
        store(file).save(validSettings().copy(wakeListening = true))
        val rawText = file.readText(Charsets.UTF_8)
        assertTrue("settings: the saved file has no wake_listening=true line:\n$rawText", rawText.lines().any { it == "wake_listening=true" })
    }

    @Test
    fun `a damaged value is off and costs nothing else`() {
        val loaded = store(fileWithText(listOf("wake_listening=yes please", "mode=SERVER"))).load()
        assertFalse("settings: a damaged value must load as off", loaded.wakeListening)
        assertEquals("settings: mode survived the damaged key", SttMode.SERVER, loaded.mode)
    }
}
