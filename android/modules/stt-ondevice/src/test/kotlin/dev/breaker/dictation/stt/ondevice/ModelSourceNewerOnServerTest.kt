package dev.breaker.dictation.stt.ondevice

import dev.breaker.dictation.stt.ondevice.SourceFixtures.MANIFEST_URL
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SERVER
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SERVER_SHA
import dev.breaker.dictation.stt.ondevice.SourceFixtures.copy
import dev.breaker.dictation.stt.ondevice.SourceFixtures.fetching
import dev.breaker.dictation.stt.ondevice.SourceFixtures.manifest
import dev.breaker.dictation.stt.ondevice.SourceFixtures.refuses
import dev.breaker.dictation.stt.ondevice.SourceFixtures.says
import dev.breaker.shared.models.ModelRegistry
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The check for another copy on the server. It asks the server only. */
class ModelSourceNewerOnServerTest {

    private val model = ModelRegistry.PARAKEET
    private val installed = "ab".repeat(32)

    @Test
    fun `another digest on the server is answered with the server's pin`() {
        val opener = FakeOpener(says(manifest(listOf(copy()))))
        val pin = ResolvedPin("$SERVER/v1/models/files/$SERVER_SHA", SERVER_SHA, 488_000_000L, PinSource.SERVER)
        assertEquals(pin, sourceOf(opener, SERVER).newerOnServer(model, installed))
        assertEquals("one request, to the server", listOf(MANIFEST_URL), opener.urls())
    }

    @Test
    fun `the digest that is installed is no other copy`() {
        val opener = FakeOpener(says(manifest(listOf(copy()))))
        assertNull(sourceOf(opener, SERVER).newerOnServer(model, SERVER_SHA))
    }

    @Test
    fun `a server that has nothing to give answers null and GitHub is never asked`() {
        val answers = listOf(
            "no answer" to failWith(IOException("cut")), "404" to refuses(404), "429" to refuses(429), "302" to refuses(302),
            "503" to refuses(503), "no manifest" to says("{}"), "no copy" to says(manifest()),
            "fetching" to says(manifest(fetching = listOf(fetching()))),
        )
        for ((what, step) in answers) {
            val opener = FakeOpener(step)
            assertNull(what, sourceOf(opener, SERVER).newerOnServer(model, installed))
            assertEquals("$what is one request, to the server", listOf(MANIFEST_URL), opener.urls())
        }
    }

    @Test
    fun `without a server or for a model that is not offered nothing is asked`() {
        val opener = FakeOpener()
        assertNull("no address", sourceOf(opener, server = null).newerOnServer(model, installed))
        assertNull("not offered", sourceOf(opener, SERVER).newerOnServer(model.copy(hosted = false), installed))
        assertEquals("no request", 0, opener.requests.size)
    }
}
