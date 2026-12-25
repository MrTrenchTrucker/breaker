package dev.breaker.server.syncapi.models

import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the two model routes refuse or leave out: other methods, odd names, other conditions, a shown header, a cache rule too many. */
internal class ModelRoutesGuardTest : ModelRouteTestBase() {

    /** Everything that is printed, or logged on any logger, while [block] runs. */
    private fun shownBy(block: () -> Unit): String {
        val shown = ByteArrayOutputStream()
        val capture = PrintStream(shown, true, "UTF-8")
        val logged = object : Handler() {
            override fun publish(record: LogRecord) {
                capture.println(listOf(record.message, record.parameters?.toList(), record.thrown))
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
        val everyLogger = Logger.getLogger("")
        val realOut = System.out
        val realErr = System.err
        System.setOut(capture)
        System.setErr(capture)
        everyLogger.addHandler(logged)
        try {
            block()
        } finally {
            everyLogger.removeHandler(logged)
            System.setOut(realOut)
            System.setErr(realErr)
        }
        return shown.toString("UTF-8")
    }

    @Test
    fun `the Authorization header is neither printed nor logged`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        val sent = listOf("Authorization" to "Bearer made-up-header-value")
        val shown = shownBy {
            println("printed control")
            Logger.getLogger("dev.breaker.server.syncapi").info("logged control")
            withModels {
                assertEquals("sync-api: manifest", HttpStatusCode.OK, ask(MANIFEST_PATH, headers = sent).status)
                repeat(6) { assertWholeArchive("request $it", ask(FILES_PATH + sha, headers = sent)) }
                assertEquals("sync-api: over the limit", HttpStatusCode.TooManyRequests, ask(FILES_PATH + sha, headers = sent).status)
                assertNotFound("no copy", ask(FILES_PATH + otherSha, "b", sent))
            }
        }
        for (control in listOf("printed control", "logged control")) {
            assertTrue("sync-api: the capture misses the $control", shown.contains(control))
        }
        assertFalse("sync-api: the header is shown in $shown", shown.contains("made-up-header-value"))
    }

    @Test
    fun `every method but GET is refused without a body and opens nothing`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        val opened = ArrayList<Path>()
        withModels(opener = { path -> opened.add(path); openForReading(path) }) {
            for (path in listOf(MANIFEST_PATH, FILES_PATH + sha)) {
                for (name in listOf("HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "TRACE")) {
                    val reply = client.request(path) {
                        method = HttpMethod(name)
                        header("X-Test-Peer", name)
                    }
                    assertTrue("sync-api: $name $path gave ${reply.status}", reply.status.value in listOf(404, 405))
                    assertEquals("sync-api: $name $path body", 0, reply.body<ByteArray>().size)
                }
            }
        }
        assertEquals("sync-api: opened", emptyList<Path>(), opened)
    }

    // None of these files is there, so 404 alone would say little: the disk must not be asked at all.
    @Test
    fun `odd forms of the name answer 404 and nothing is looked for`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        val lookedFor = ArrayList<Path>()
        val odd = listOf(
            "/v1/models", "/v1/models/", "/v1/models/files", FILES_PATH, "$FILES_PATH$sha/x", "$FILES_PATH$sha.tar.bz2",
            "$FILES_PATH$sha%00", "$FILES_PATH$sha%20", "$FILES_PATH$sha%0A", "$FILES_PATH%0A$sha", "${FILES_PATH}archives%2F$sha",
            "$FILES_PATH${sha.dropLast(1)}%EF%BC%90",
        )
        withModels(lengthOf = { path -> lookedFor.add(path); regularFileLength(path) }) {
            for ((index, path) in odd.withIndex()) {
                assertEquals("sync-api: $path", HttpStatusCode.NotFound, ask(path, "odd-$index").status)
            }
        }
        assertEquals("sync-api: looked for", emptyList<Path>(), lookedFor)
    }

    @Test
    fun `a condition other than If-Range changes nothing`() {
        writeArchive()
        withModels {
            for ((name, value) in listOf("If-None-Match" to sha, "If-Match" to otherSha)) {
                assertWholeArchive(name, ask(FILES_PATH + sha, headers = listOf(name to "\"$value\"")))
            }
            val later = listOf("If-Modified-Since" to "Fri, 31 Dec 2100 00:00:00 GMT")
            assertWholeArchive("If-Modified-Since", ask(FILES_PATH + sha, headers = later))
        }
    }

    // The manifest and the archives promise no-store. Every other answer promises its own header only, or none.
    @Test
    fun `an answer without content has no cache rule and no etag`() {
        writeArchive()
        val answers = ArrayList<Pair<Int, Reply>>()
        withModels {
            answers.add(404 to ask(MANIFEST_PATH))
            answers.add(404 to ask(FILES_PATH + otherSha))
            answers.add(404 to ask(FILES_PATH + "readme"))
            answers.add(416 to ask(FILES_PATH + sha, headers = listOf("Range" to "bytes=200001-")))
            repeat(3) { ask(FILES_PATH + otherSha) }
            answers.add(429 to ask(FILES_PATH + sha))
            Files.createDirectory(models.resolve("manifest.json"))
            answers.add(503 to ask(MANIFEST_PATH))
        }
        for ((status, reply) in answers) {
            assertEquals("sync-api: status", status, reply.status.value)
            assertEquals("sync-api: cache rule of a $status", null, reply.headers["Cache-Control"])
            assertEquals("sync-api: etag of a $status", null, reply.headers["ETag"])
        }
    }
}
