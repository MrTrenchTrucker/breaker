package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server wait is one settings key: written, read back, and ignored when out of range or unparsable. */
class SettingsServerWaitTest : SettingsFileStoreTestBase() {

    @Test
    fun `a saved server wait comes back from a new store over the same file`() {
        val file = newFile()
        store(file).save(validSettings().copy(serverWaitSeconds = 45))

        assertEquals(45, store(file).load().serverWaitSeconds)
        assertTrue(
            "the saved file has no server_wait_seconds=45 line",
            file.readText(Charsets.UTF_8).lines().any { it == "server_wait_seconds=45" },
        )
    }

    @Test
    fun `an out of range server wait is ignored and costs no other key`() {
        val high = store(fileWith(KEY_SERVER_WAIT_SECONDS, "61")).load()
        assertEquals(AppSettings().serverWaitSeconds, high.serverWaitSeconds)
        assertEquals("every other key still reads back", validSettings(), high)

        val low = store(fileWith(KEY_SERVER_WAIT_SECONDS, "2")).load()
        assertEquals(AppSettings().serverWaitSeconds, low.serverWaitSeconds)
        assertEquals("every other key still reads back", validSettings(), low)
    }

    @Test
    fun `the bounds themselves are read as given`() {
        assertEquals(3, store(fileWith(KEY_SERVER_WAIT_SECONDS, "3")).load().serverWaitSeconds)
        assertEquals(60, store(fileWith(KEY_SERVER_WAIT_SECONDS, "60")).load().serverWaitSeconds)
    }

    @Test
    fun `an unparsable server wait is ignored and costs no other key`() {
        val loaded = store(fileWith(KEY_SERVER_WAIT_SECONDS, "ten")).load()
        assertEquals(AppSettings().serverWaitSeconds, loaded.serverWaitSeconds)
        assertEquals("every other key still reads back", validSettings(), loaded)
    }
}
