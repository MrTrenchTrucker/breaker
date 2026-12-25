package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.UpstreamAsset
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The bytes of an asset in the download tests: more than one chunk, and no two parts alike. */
internal fun assetBytes(size: Int): ByteArray = ByteArray(size) { (it * 31 + it / 251).toByte() }

internal fun assetOf(id: Long, size: Int): UpstreamAsset =
    UpstreamAsset(id, "model.tar.bz2", size.toLong(), null, "2026-12-24T15:10:48Z", "uploaded")

class AssetDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val github = FakeGitHub()
    private val bytes = assetBytes(200_000)
    private val asset = assetOf(935169431, bytes.size)
    private lateinit var part: Path

    @Before
    fun setUp() {
        part = folder.root.toPath().resolve("model.tar.bz2.part")
    }

    @After
    fun stop() = github.close()

    @Test
    fun `the file behind the signed address is written byte for byte`() {
        github.download(asset.id, Reply(200, bytes))

        AssetDownload(github).download(asset, part)

        assertArrayEquals(bytes, Files.readAllBytes(part))
        assertEquals(listOf(FakeGitHub.assetUrl(asset.id), FakeGitHub.signedUrl(asset.id)), github.urls)
    }

    @Test
    fun `an answer without a declared length is read to its end`() {
        github.download(asset.id, Reply(200, bytes, sending = Sending.CHUNKED))

        AssetDownload(github).download(asset, part)

        assertArrayEquals(bytes, Files.readAllBytes(part))
    }

    @Test
    fun `the hook of the fake runs while the download is not done`() {
        val done = AtomicBoolean()
        val seen = CopyOnWriteArrayList<Boolean>()
        github.download(asset.id, Reply(200, bytes, midBody = { seen.add(done.get()) }))

        AssetDownload(github).download(asset, part)
        done.set(true)

        assertEquals(listOf(false), seen)
    }

    @Test
    fun `every hop asks for the bytes, names the program and never signs in`() {
        github.download(asset.id, Reply(200, bytes))
        AssetDownload(github).download(asset, part)

        assertEquals(2, github.received.size)
        for (headers in github.received) {
            assertEquals("application/octet-stream", headers["accept"])
            assertEquals("breaker-model-mirror", headers["user-agent"])
            assertEquals("a header beyond the known ones", emptySet<String>(), headers.keys - setOf("accept", "user-agent", "host", "connection"))
        }
        for (request in github.asked) {
            assertEquals(Duration.ofSeconds(15), request.connectTimeout)
            assertEquals(Duration.ofSeconds(60), request.readTimeout)
        }
    }

    @Test
    fun `each redirect status is followed and so are five redirects`() {
        val hops = (1L..5L).map { FakeGitHub.signedUrl(it) }
        github.on(FakeGitHub.assetUrl(asset.id), FakeGitHub.redirect(hops[0], 301))
        listOf(302, 303, 307, 308).forEachIndexed { index, status ->
            github.on(hops[index], FakeGitHub.redirect(hops[index + 1], status))
        }
        github.on(hops[4], Reply(200, bytes))

        AssetDownload(github).download(asset, part)

        assertArrayEquals(bytes, Files.readAllBytes(part))
        assertEquals(6, github.urls.size)
    }

    @Test
    fun `a redirect to a path stays on the asset host`() {
        github.on(FakeGitHub.assetUrl(asset.id), FakeGitHub.redirect(FakeGitHub.signedUrl(1)))
        github.on(FakeGitHub.signedUrl(1), FakeGitHub.redirect("/other/file"))
        github.on("https://release-assets.githubusercontent.com/other/file", Reply(200, bytes))

        AssetDownload(github).download(asset, part)

        assertArrayEquals(bytes, Files.readAllBytes(part))
    }

    @Test
    fun `a leftover of an earlier try is written over`() {
        Files.write(part, assetBytes(300_000))
        github.download(asset.id, Reply(200, bytes))

        AssetDownload(github).download(asset, part)

        assertArrayEquals(bytes, Files.readAllBytes(part))
    }

    @Test
    fun `the file has the rights of any new file here`() {
        // The file is renamed into the folder that another container reads, so a private temporary file will not do.
        val plain = Files.write(folder.root.toPath().resolve("plain"), byteArrayOf(1))
        github.download(asset.id, Reply(200, bytes))

        AssetDownload(github).download(asset, part)

        assertEquals(Files.getPosixFilePermissions(plain), Files.getPosixFilePermissions(part))
    }

    @Test
    fun `a whole body that is shorter than the asset is left to the size check`() {
        val shorter = bytes.copyOf(150_000)
        github.download(asset.id, Reply(200, shorter))

        AssetDownload(github).download(asset, part)

        assertArrayEquals(shorter, Files.readAllBytes(part))
    }
}
