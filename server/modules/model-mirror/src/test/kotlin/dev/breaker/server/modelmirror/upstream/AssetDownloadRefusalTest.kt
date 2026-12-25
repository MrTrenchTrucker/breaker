package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.MirrorReason
import dev.breaker.server.modelmirror.MirrorReason.DOWNLOAD_FAILED
import dev.breaker.server.modelmirror.MirrorReason.UPSTREAM_RATE_LIMITED
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssetDownloadRefusalTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val github = FakeGitHub()
    private val bytes = assetBytes(200_000)
    private val asset = assetOf(5, bytes.size)
    private lateinit var part: Path

    @Before
    fun setUp() {
        part = folder.root.toPath().resolve("model.tar.bz2.part")
    }

    @After
    fun stop() = github.close()

    /** The download must refuse with [reason] and leave no file, not even one of an earlier try. */
    private fun assertDownloadFails(what: String, reason: MirrorReason, download: AssetDownload = AssetDownload(github)) {
        Files.write(part, byteArrayOf(1, 2, 3))
        assertFails(what, reason) { download.download(asset, part) }
        assertFalse("the part file is still there after $what", Files.exists(part))
    }

    /** A download whose one answer is [body], with no network. */
    private fun answering(body: InputStream, nanoTime: () -> Long = { 0L }): AssetDownload =
        AssetDownload({ UpstreamAnswer(200, emptyMap(), body) }, nanoTime)

    @Test
    fun `a redirect to any other address is refused before it is asked`() {
        val refused = listOf(
            "https://example.com/file",
            "https://release-assets.githubusercontent.com.example.com/file",
            "https://github.com/k2-fsa/sherpa-onnx/file",
            "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/6",
            "/repos/k2-fsa/sherpa-onnx/releases/assets/6",
            "http://release-assets.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com:8443/file",
            "https://user@release-assets.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com@example.com/file",
            "file:///etc/hostname",
            "not an address",
        )
        for (address in refused) {
            // Each address would answer with the right bytes, so only the rule can refuse it.
            if (address.startsWith("https://")) github.on(address, Reply(200, bytes))
            github.on("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/6", Reply(200, bytes))
            github.on(FakeGitHub.assetUrl(asset.id), FakeGitHub.redirect(address))
            assertDownloadFails("a redirect to $address", DOWNLOAD_FAILED)
            assertEquals("asked after a redirect to $address", FakeGitHub.assetUrl(asset.id), github.urls.last())
        }
    }

    @Test
    fun `port 443 written out is the same address`() {
        val address = "https://release-assets.githubusercontent.com:443/file"
        github.on(FakeGitHub.assetUrl(asset.id), FakeGitHub.redirect(address))
        github.on(address, Reply(200, bytes))

        AssetDownload(github).download(asset, part)

        assertEquals(bytes.size.toLong(), Files.size(part))
    }

    @Test
    fun `a sixth redirect is refused and not asked`() {
        val hops = (1L..6L).map { FakeGitHub.signedUrl(it) }
        github.on(FakeGitHub.assetUrl(asset.id), FakeGitHub.redirect(hops[0]))
        for (index in 0..4) github.on(hops[index], FakeGitHub.redirect(hops[index + 1]))
        github.on(hops[5], Reply(200, bytes))

        assertDownloadFails("a sixth redirect", DOWNLOAD_FAILED)
        assertEquals(hops[4], github.urls.last())
    }

    @Test
    fun `a redirect that names no address is refused`() {
        github.on(FakeGitHub.assetUrl(asset.id), Reply(302))

        assertDownloadFails("a redirect without a location", DOWNLOAD_FAILED)
    }

    @Test
    fun `a 403 or a 429 is the rate limit on either host`() {
        for (status in listOf(403, 429)) {
            github.download(asset.id, Reply(status, bytes))
            assertDownloadFails("a $status of the asset host", UPSTREAM_RATE_LIMITED)
            github.on(FakeGitHub.assetUrl(asset.id), Reply(status))
            assertDownloadFails("a $status of the API", UPSTREAM_RATE_LIMITED)
        }
    }

    @Test
    fun `any other status fails, even with the right bytes in the answer`() {
        for (status in listOf(201, 206, 300, 404, 500, 503)) {
            github.download(asset.id, Reply(status, bytes))
            assertDownloadFails("a $status", DOWNLOAD_FAILED)
        }
    }

    @Test
    fun `an answer that declares more than the asset holds is refused unread`() {
        val unread = object : InputStream() {
            override fun read(): Int = throw AssertionError("the body was read")
        }
        val declared = mapOf("content-length" to (asset.size + 1).toString())

        assertDownloadFails("a declared length over the size", DOWNLOAD_FAILED, AssetDownload({ UpstreamAnswer(200, declared, unread) }))
    }

    @Test
    fun `a body longer than the asset is cut off`() {
        github.download(asset.id, Reply(200, bytes + 1, sending = Sending.CHUNKED))
        assertDownloadFails("one byte more", DOWNLOAD_FAILED)

        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int = 7
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                read += length
                if (read > 10L * asset.size) throw AssertionError("an endless body was read on")
                return length
            }
        }
        assertDownloadFails("an endless body", DOWNLOAD_FAILED, answering(endless))
        assertTrue("read $read bytes of an asset of ${asset.size}", read <= asset.size + 64 * 1024)
    }

    @Test
    fun `no answer, or one that breaks off, fails`() {
        for (sending in listOf(Sending.NO_ANSWER, Sending.CUT)) {
            github.download(asset.id, Reply(200, bytes, sending = sending))
            assertDownloadFails("a download with $sending", DOWNLOAD_FAILED)
        }
    }

    @Test
    fun `what was written before the break is deleted`() {
        var written = 0L
        val breaking = object : InputStream() {
            private val first = ByteArrayInputStream(bytes, 0, 1000)
            override fun read(): Int = first.read()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val got = first.read(buffer, offset, length)
                if (got > 0) return got
                written = Files.size(part)
                throw IOException("reset")
            }
        }

        assertDownloadFails("a break after 1000 bytes", DOWNLOAD_FAILED, answering(breaking))
        assertEquals("bytes on disk at the break", 1000L, written)
    }

    @Test
    fun `a download over two hours ends, however steadily it comes`() {
        var now = 0L
        var reads = 0
        // Ten bytes each quarter of an hour: no single read is slow, only the whole of it is.
        val trickle = object : InputStream() {
            override fun read(): Int = 7
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reads++
                if (reads > 100) throw AssertionError("still reading after $reads reads")
                now += Duration.ofMinutes(15).toNanos()
                return 10
            }
        }

        assertDownloadFails("a download without an end", DOWNLOAD_FAILED, answering(trickle) { now })
        assertEquals("two hours are eight reads, and the ninth is over them", 9, reads)
    }

    @Test
    fun `the two hours count over the redirects too`() {
        var now = 0L
        val slow = UpstreamHttp { request ->
            github.get(request).also { now += Duration.ofMinutes(121).toNanos() }
        }
        github.download(asset.id, Reply(200, bytes))

        assertDownloadFails("a redirect that came too late", DOWNLOAD_FAILED, AssetDownload(slow) { now })
        assertEquals("the second address is not asked any more", listOf(FakeGitHub.assetUrl(asset.id)), github.urls)
    }

    @Test
    fun `a file that cannot be written fails the download`() {
        github.download(asset.id, Reply(200, bytes))
        val nowhere = folder.root.toPath().resolve("missing").resolve("model.part")

        assertFails("a folder that is not there", DOWNLOAD_FAILED) { AssetDownload(github).download(asset, nowhere) }
    }
}
