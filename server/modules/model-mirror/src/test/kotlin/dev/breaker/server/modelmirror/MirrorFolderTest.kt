package dev.breaker.server.modelmirror

import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Where the volume is, by the environment of the process. */
class MirrorFolderTest {
    @Test
    fun `the variable names the folder and without it the folder is the one compose mounts`() {
        assertEquals(Path.of("/srv/models"), mirrorFolder(mapOf("BREAKER_MODEL_MIRROR_DIR" to "/srv/models")))
        assertEquals(Path.of("/var/lib/breaker/models"), mirrorFolder(emptyMap()))
        assertEquals(Path.of("/var/lib/breaker/models"), mirrorFolder(mapOf("BREAKER_MODEL_MIRROR_DIR" to " ")))
    }

    @Test
    fun `a folder that is not absolute is refused with the name of the variable and not its value`() {
        val refused = assertThrows(IllegalArgumentException::class.java) {
            mirrorFolder(mapOf("BREAKER_MODEL_MIRROR_DIR" to "srv/models"))
        }
        assertEquals("model-mirror: BREAKER_MODEL_MIRROR_DIR must be an absolute path", refused.message)
    }
}
