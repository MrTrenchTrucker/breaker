package dev.breaker.server.syncapi.models

import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** `GET /v1/models/manifest.json` hands out the bytes on disk, or says that there is no copy or no readable one. */
internal class ModelManifestRouteTest : ModelRouteTestBase() {

    private val unavailable = """{"error":"models_unavailable"}"""

    // Every byte value, so an answer that was decoded, parsed or written anew could not be equal.
    private val anyBytes = ByteArray(256) { index -> index.toByte() }

    private fun manifest(): Reply {
        var reply: Reply? = null
        withModels { reply = ask(MANIFEST_PATH) }
        return checkNotNull(reply)
    }

    @Test
    fun `the manifest is answered byte for byte and is never cached`() {
        writeManifest(anyBytes)
        val reply = manifest()
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertArrayEquals("sync-api: the bytes on disk", anyBytes, reply.bytes)
        assertEquals("sync-api: content type", "application/json", reply.headers["Content-Type"])
        assertEquals("sync-api: cache rule", "no-store", reply.headers["Cache-Control"])
    }

    @Test
    fun `a missing manifest answers 404`() {
        assertNotFound("no manifest", manifest())
    }

    @Test
    fun `a missing models folder answers 404`() {
        Files.delete(models)
        assertNotFound("no folder", manifest())
    }

    // A folder in the place of the file: it is there, and reading it fails for every user, root included.
    @Test
    fun `a manifest that cannot be read answers 503`() {
        Files.createDirectory(models.resolve("manifest.json"))
        assertJson("a folder as manifest", HttpStatusCode.ServiceUnavailable, unavailable, manifest())
    }

    @Test
    fun `a manifest of exactly 65536 bytes is served and one byte more answers 503`() {
        writeManifest(ByteArray(65_536) { 'a'.code.toByte() })
        assertEquals("sync-api: at the cap", 65_536, manifest().bytes.size)
        writeManifest(ByteArray(65_537) { 'a'.code.toByte() })
        assertJson("over the cap", HttpStatusCode.ServiceUnavailable, unavailable, manifest())
    }
}
