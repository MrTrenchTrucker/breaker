package dev.breaker.server.syncapi.models

import io.ktor.http.HttpStatusCode
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHUNK = 65_536

/** An archive is several hundred megabytes: it is read in small pieces, opened once for an answer and always closed. */
internal class ModelArchiveStreamTest : ModelRouteTestBase() {

    /** Notes how much every read asks for, and says when it is closed. It gives at most [most] bytes at a time. */
    private class WatchedArchive(private val real: SeekableByteChannel, private val most: Int = Int.MAX_VALUE) :
        SeekableByteChannel by real {
        val reads = ArrayList<Int>()
        val closed = CompletableDeferred<Unit>()

        override fun read(target: ByteBuffer): Int {
            reads.add(target.remaining())
            if (target.remaining() <= most) return real.read(target)
            val end = target.limit()
            target.limit(target.position() + most)
            return real.read(target).also { target.limit(end) }
        }

        override fun close() {
            real.close()
            closed.complete(Unit)
        }
    }

    private fun watched(file: Path, most: Int = Int.MAX_VALUE): WatchedArchive =
        WatchedArchive(FileChannel.open(file, StandardOpenOption.READ), most)

    private fun copied(archive: SeekableByteChannel, from: Long, length: Long): ByteArray {
        val got = ByteArrayOutputStream()
        archive.use { runBlocking { copyArchive(it, from, length) { chunk, count -> got.write(chunk, 0, count) } } }
        return got.toByteArray()
    }

    @Test
    fun `no read asks for more than one chunk and none asks past the end`() {
        val archive = watched(writeArchive())
        assertArrayEquals("sync-api: every byte", archiveBytes, copied(archive, 0, 200_001))
        assertEquals("sync-api: what the reads asked for", listOf(CHUNK, CHUNK, CHUNK, 200_001 - 3 * CHUNK), archive.reads)
    }

    @Test
    fun `reads that give less than they were asked for lose nothing`() {
        val archive = watched(writeArchive(), most = 30_000)
        assertArrayEquals("sync-api: the rest", archiveBytes.copyOfRange(70_000, 200_001), copied(archive, 70_000, 200_001))
    }

    @Test
    fun `a file that ends before its promised length is an error and not a short answer`() {
        val failure = runCatching { copied(watched(writeArchive()), 0, 200_002) }.exceptionOrNull()
        assertTrue("sync-api: the failure is $failure", failure is EOFException)
    }

    // The bytes go out after the route has answered, so an archive that is closed too early would send none.
    @Test
    fun `an answer with bytes opens the archive once and closes it after the last byte`() {
        val file = writeArchive()
        for ((range, start) in listOf("none" to 0, "bytes=7-" to 7)) {
            val opened = ArrayList<Path>()
            val archive = watched(file)
            withModels(opener = { path -> opened.add(path); archive }) {
                val reply = ask(FILES_PATH + sha, "peer-$start", listOf("Range" to range))
                assertArrayEquals("sync-api: $range bytes", archiveBytes.copyOfRange(start, 200_001), reply.bytes)
                withTimeout(30_000) { archive.closed.await() }
            }
            assertEquals("sync-api: $range opened", listOf(file), opened)
            assertTrue("sync-api: $range reads ${archive.reads}", archive.reads.size == 4 && archive.reads.all { it <= CHUNK })
        }
    }

    @Test
    fun `an answer without bytes opens nothing`() {
        writeArchive()
        val opened = ArrayList<Path>()
        withModels(opener = { path -> opened.add(path); openForReading(path) }) {
            val past = ask(FILES_PATH + sha, headers = listOf("Range" to "bytes=200001-"))
            assertEquals("sync-api: past the end", HttpStatusCode.RequestedRangeNotSatisfiable, past.status)
            assertNotFound("no copy", ask(FILES_PATH + otherSha))
        }
        assertEquals("sync-api: opened", emptyList<Path>(), opened)
    }

    @Test
    fun `a bad name and a limited request never reach the disk`() {
        val lookedFor = ArrayList<Path>()
        withModels(lengthOf = { path -> lookedFor.add(path); null }) {
            assertNotFound("a bad name", ask(FILES_PATH + "readme"))
            repeat(5) { assertNotFound("no copy", ask(FILES_PATH + sha)) }
            assertEquals("sync-api: over the limit", HttpStatusCode.TooManyRequests, ask(FILES_PATH + sha).status)
        }
        assertEquals("sync-api: only the five good names inside the limit are looked for", 5, lookedFor.size)
    }
}
