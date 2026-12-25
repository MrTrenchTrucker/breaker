package dev.breaker.server.syncapi.models

import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** `GET /v1/models/files/{sha256}`: the whole archive, the rest of it, and every request that gets neither. */
internal class ModelFileRouteTest : ModelRouteTestBase() {

    private var asked = 0

    // Each question has an address of its own, so the limit of the route stays out of these tests.
    private fun askAll(questions: List<Pair<String, List<Pair<String, String>>>>): List<Reply> {
        val replies = ArrayList<Reply>()
        withModels {
            for ((path, headers) in questions) {
                asked += 1
                replies.add(ask(path, "peer-$asked", headers))
            }
        }
        return replies
    }

    private fun askWith(vararg headers: Pair<String, String>): Reply =
        askAll(listOf(FILES_PATH + sha to headers.toList())).single()

    private fun range(value: String): Pair<String, String> = "Range" to value

    private fun ifRange(value: String): Pair<String, String> = "If-Range" to value

    @Test
    fun `a request without a range gets the whole archive`() {
        writeArchive()
        val reply = askWith()
        assertWholeArchive("no range", reply)
        assertEquals("sync-api: content type", "application/octet-stream", reply.headers["Content-Type"])
        assertEquals("sync-api: length", "200001", reply.headers["Content-Length"])
        assertEquals("sync-api: etag", "\"$sha\"", reply.headers["ETag"])
        assertEquals("sync-api: cache rule", "no-store", reply.headers["Cache-Control"])
    }

    @Test
    fun `an open range gets the bytes from the asked one to the end`() {
        writeArchive()
        for (start in listOf(0, 1, 65_536, 131_073, 200_000)) {
            val reply = askWith(range("bytes=$start-"))
            assertEquals("sync-api: from $start status", HttpStatusCode.PartialContent, reply.status)
            assertEquals("sync-api: from $start range", "bytes $start-200000/200001", reply.headers["Content-Range"])
            assertEquals("sync-api: from $start length", (200_001 - start).toString(), reply.headers["Content-Length"])
            assertArrayEquals("sync-api: from $start bytes", archiveBytes.copyOfRange(start, 200_001), reply.bytes)
            assertEquals("sync-api: from $start etag", "\"$sha\"", reply.headers["ETag"])
            assertEquals("sync-api: from $start cache rule", "no-store", reply.headers["Cache-Control"])
        }
    }

    @Test
    fun `a range that starts at or past the end answers 416 with the length and no body`() {
        writeArchive()
        for (start in listOf("200001", "200002", "9".repeat(40))) {
            val reply = askWith(range("bytes=$start-"))
            assertEquals("sync-api: from $start status", HttpStatusCode.RequestedRangeNotSatisfiable, reply.status)
            assertEquals("sync-api: from $start range", "bytes */200001", reply.headers["Content-Range"])
            assertEquals("sync-api: from $start body", 0, reply.bytes.size)
        }
    }

    @Test
    fun `the range holds only for the archive that If-Range names`() {
        writeArchive()
        val same = askWith(range("bytes=5-"), ifRange("\"$sha\""))
        assertEquals("sync-api: same content", HttpStatusCode.PartialContent, same.status)
        assertArrayEquals("sync-api: the rest", archiveBytes.copyOfRange(5, 200_001), same.bytes)
        for (other in listOf("\"$otherSha\"", sha, "W/\"$sha\"", "Thu, 24 Dec 2026 15:10:48 GMT")) {
            assertWholeArchive("If-Range $other", askWith(range("bytes=5-"), ifRange(other)))
        }
        assertWholeArchive("other content, past the end", askWith(range("bytes=200001-"), ifRange("\"$otherSha\"")))
    }

    @Test
    fun `any other form of range is ignored`() {
        writeArchive()
        for (form in listOf("bytes=0-9", "bytes=-5", "bytes=5-,9-", "bytes=0-1,5-", "bytes=", "bytes=x-", "bytes=+5-", "items=5-", "5-")) {
            assertWholeArchive("range $form", askWith(range(form)))
        }
    }

    // Each of these names a file that is there, so only the rule about the name can answer 404.
    @Test
    fun `a name that is not 64 lowercase hex digits answers 404`() {
        val names = listOf(sha.uppercase(), sha.dropLast(1), sha + "0", sha.dropLast(1) + "g", "readme")
        for (name in names) writeArchive(name)
        for (folder in listOf(models, outside)) Files.write(folder.resolve("$sha.tar.bz2"), archiveBytes)
        val questions = (names + "..%2F$sha" + "..%2f..%2f$sha" + "%2e%2e%2F$sha").map { FILES_PATH + it to emptyList<Pair<String, String>>() }
        for ((question, reply) in questions.zip(askAll(questions))) assertNotFound(question.first, reply)
    }

    @Test
    fun `an archive that is not there answers 404 with or without the folder`() {
        assertNotFound("no archives folder", askWith())
        writeArchive(otherSha)
        assertNotFound("another archive only", askWith())
        Files.write(models.resolve("archives").resolve("$sha.tar.bz2.part"), archiveBytes)
        assertNotFound("a part of it only", askWith())
    }

    @Test
    fun `a folder in the place of the archive answers 404`() {
        Files.createDirectories(models.resolve("archives").resolve("$sha.tar.bz2"))
        assertNotFound("a folder", askWith())
    }

    @Test
    fun `a link that leads out of the archives is not followed`() {
        val secret = Files.write(outside.resolve("secret"), archiveBytes)
        Files.createDirectories(models.resolve("archives"))
        Files.createSymbolicLink(models.resolve("archives").resolve("$sha.tar.bz2"), secret)
        assertNotFound("a link", askWith())
    }

    @Test
    fun `a query value named like the path value changes nothing`() {
        writeArchive()
        val none = emptyList<Pair<String, String>>()
        val replies = askAll(listOf("$FILES_PATH$otherSha?sha256=$sha" to none, "$FILES_PATH$sha?sha256=$otherSha" to none))
        assertNotFound("the path names no copy", replies[0])
        assertWholeArchive("the path names the copy", replies[1])
    }

    @Test
    fun `an empty archive is an empty answer`() {
        writeArchive(bytes = ByteArray(0))
        val reply = askWith()
        assertWholeArchive("no bytes", reply, ByteArray(0))
        assertEquals("sync-api: length", "0", reply.headers["Content-Length"])
    }
}
