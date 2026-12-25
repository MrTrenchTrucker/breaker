package dev.breaker.server.syncapi.models

import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AccessMode
import java.nio.file.CopyOption
import java.nio.file.DirectoryStream
import java.nio.file.FileStore
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.StandardOpenOption
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileAttributeView
import java.nio.file.attribute.UserPrincipalLookupService
import java.nio.file.spi.FileSystemProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the two model routes do with the disk when it is not as it should be, and that they never write to it. */
internal class ModelRoutesDiskTest : ModelRouteTestBase() {

    @Test
    fun `an archive whose reading breaks off is closed and the answer does not look whole`() {
        val real = openForReading(writeArchive())
        val closed = CompletableDeferred<Unit>()
        val broken = object : SeekableByteChannel by real {
            private var reads = 0

            override fun read(target: ByteBuffer): Int {
                reads += 1
                if (reads == 2) throw IOException("sync-api test: the disk")
                return real.read(target)
            }

            override fun close() {
                real.close()
                closed.complete(Unit)
            }
        }
        withModels(opener = { broken }) {
            val got = runCatching { ask(FILES_PATH + sha).bytes.size }
            assertTrue("sync-api: a broken answer looks whole: $got", got.getOrDefault(0) < archiveBytes.size)
            withTimeout(30_000) { closed.await() }
        }
    }

    @Test
    fun `an archive this server may not read answers 404 and is not opened`() {
        val file = writeArchive()
        assertEquals("sync-api: with the right to read it has a length", 200_001L, regularFileLength(file))
        val opened = ArrayList<Path>()
        withModels(
            lengthOf = { path -> regularFileLength(UnreadablePath(path)) },
            opener = { path -> opened.add(path); openForReading(path) },
        ) {
            assertNotFound("no right to read", ask(FILES_PATH + sha))
        }
        assertEquals("sync-api: opened", emptyList<Path>(), opened)
    }

    // The folder is mounted read-only for this server: making anything there would stop it.
    @Test
    fun `nothing is made in the models folder and a missing folder is not made`() {
        withModels {
            assertNotFound("manifest, empty folder", ask(MANIFEST_PATH))
            assertNotFound("archive, empty folder", ask(FILES_PATH + sha))
        }
        assertEquals("sync-api: made in the folder", emptyList<String>(), models.toFile().list().orEmpty().toList())
        Files.delete(models)
        withModels {
            assertNotFound("manifest, no folder", ask(MANIFEST_PATH, "b"))
            assertNotFound("archive, no folder", ask(FILES_PATH + sha, "b"))
        }
        assertFalse("sync-api: the folder itself is made", Files.exists(models))
    }

    // One byte is written behind a hole of 2 GiB, so the file takes next to no disk. Reading it whole is refused by the
    // runtime before the first byte, because no array is that long: only a reader that stops at the cap can answer.
    @Test
    fun `a manifest of any length is read up to the cap only`() {
        val options = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE)
        val file = models.resolve("manifest.json")
        FileChannel.open(file, options).use { it.write(ByteBuffer.wrap(ByteArray(1)), Int.MAX_VALUE + 1L) }
        assertEquals("sync-api: length", Int.MAX_VALUE + 2L, Files.size(file))
        withModels {
            assertJson("a very long manifest", HttpStatusCode.ServiceUnavailable, """{"error":"models_unavailable"}""", ask(MANIFEST_PATH))
        }
    }
}

/** [real], where nobody may read it. A file mode cannot play this part: root may read every file. */
private class UnreadablePath(private val real: Path) : Path by real {
    override fun getFileSystem(): FileSystem = UnreadableFileSystem(real)
}

private class UnreadableFileSystem(private val real: Path) : FileSystem() {
    override fun provider(): FileSystemProvider = UnreadableProvider(real)
    override fun close(): Unit = Unit
    override fun isOpen(): Boolean = true
    override fun isReadOnly(): Boolean = true
    override fun getSeparator(): String = "/"
    override fun getRootDirectories(): Iterable<Path> = notAsked()
    override fun getFileStores(): Iterable<FileStore> = notAsked()
    override fun supportedFileAttributeViews(): Set<String> = notAsked()
    override fun getPath(first: String, vararg more: String): Path = notAsked()
    override fun getPathMatcher(syntaxAndPattern: String): PathMatcher = notAsked()
    override fun getUserPrincipalLookupService(): UserPrincipalLookupService = notAsked()
    override fun newWatchService(): WatchService = notAsked()
}

/** Gives the real attributes of [real] and refuses the right to read it. Nothing else is asked of it. */
private class UnreadableProvider(private val real: Path) : FileSystemProvider() {
    override fun <A : BasicFileAttributes> readAttributes(path: Path, type: Class<A>, vararg options: LinkOption): A =
        Files.readAttributes(real, type, *options)

    override fun checkAccess(path: Path, vararg modes: AccessMode) {
        if (AccessMode.READ in modes) throw AccessDeniedException(real.toString())
    }

    override fun getScheme(): String = notAsked()
    override fun newFileSystem(uri: URI, env: Map<String, *>): FileSystem = notAsked()
    override fun getFileSystem(uri: URI): FileSystem = notAsked()
    override fun getPath(uri: URI): Path = notAsked()
    override fun newByteChannel(path: Path, options: Set<OpenOption>, vararg attrs: FileAttribute<*>): SeekableByteChannel = notAsked()
    override fun newDirectoryStream(dir: Path, filter: DirectoryStream.Filter<in Path>): DirectoryStream<Path> = notAsked()
    override fun createDirectory(dir: Path, vararg attrs: FileAttribute<*>): Unit = notAsked()
    override fun delete(path: Path): Unit = notAsked()
    override fun copy(source: Path, target: Path, vararg options: CopyOption): Unit = notAsked()
    override fun move(source: Path, target: Path, vararg options: CopyOption): Unit = notAsked()
    override fun isSameFile(path: Path, path2: Path): Boolean = notAsked()
    override fun isHidden(path: Path): Boolean = notAsked()
    override fun getFileStore(path: Path): FileStore = notAsked()
    override fun <V : FileAttributeView> getFileAttributeView(path: Path, type: Class<V>, vararg options: LinkOption): V? = notAsked()
    override fun readAttributes(path: Path, attributes: String, vararg options: LinkOption): Map<String, Any> = notAsked()
    override fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption): Unit = notAsked()
}

private fun notAsked(): Nothing = throw UnsupportedOperationException("sync-api test: the route does not ask for this")
