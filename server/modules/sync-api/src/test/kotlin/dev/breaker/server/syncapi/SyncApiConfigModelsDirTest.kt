package dev.breaker.server.syncapi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** BREAKER_SYNC_API_MODELS_DIR: unset is the folder the deploy mounts, an absolute path is kept, anything else stops the start. */
class SyncApiConfigModelsDirTest {

    private val name = "BREAKER_SYNC_API_MODELS_DIR"

    private fun modelsDir(vararg set: Pair<String, String>): String =
        SyncApiConfig.fromEnv(mapOf(SyncApiConfig.ENV_DB to "x.db") + set).modelsDir

    @Test
    fun `an unset models folder is the one the deploy mounts`() {
        assertEquals("/var/lib/breaker/models", modelsDir())
    }

    @Test
    fun `an absolute path is kept as written`() {
        for (path in listOf("/srv/models", "/srv/my models/")) {
            assertEquals("kept", path, modelsDir(name to path))
        }
    }

    @Test
    fun `anything that is not an absolute path is refused by name and is not repeated`() {
        for (value in listOf("", "   ", "models-here", "./models-here", "../models-here", "~/models-here", "/models-here\u0000")) {
            val refusal = runCatching { modelsDir(name to value) }.exceptionOrNull()
            assertTrue("'$value' must be refused but gave $refusal", refusal is IllegalArgumentException)
            val message = refusal?.message.orEmpty()
            assertTrue("the refusal must start with sync-api and name $name but was: $message", message.startsWith("sync-api: $name "))
            assertFalse("the refusal repeats the value: $message", message.contains("models-here"))
        }
    }
}
