package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException

/**
 * A download that breaks off keeps its partial file and a small sidecar, and the next fetch of the
 * same id asks for the rest with Range and If-Range. Every reply that does not prove it continues
 * the same bytes either restarts from zero (a 200) or deletes the partial and fails (anything else).
 */
class HttpModelFetcherResumeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var staging: File

    private val payload = ByteArray(10_000) { ((it * 31) % 251).toByte() }
    private val size = payload.size.toLong()
    private val entry = testEntry(sha256 = httpTestSha256Hex(payload), sizeBytes = size)

    @Before
    fun setUp() {
        staging = tmp.newFolder("staging")
    }

    private fun attempt(opener: FakeOpener, fetcher: HttpModelFetcher = fetcherOf(opener)): Attempt =
        attemptModel(fetcher, entry, staging)

    private fun nothingStaged(claim: String) = assertEquals("$claim: nothing is left in staging", emptyList<String>(), stagedNames(staging))

    private fun assertKept(claim: String, prefixBytes: Int) {
        assertEquals("$claim: the partial and its sidecar stay", listOf("tiny.download", "tiny.download.meta"), stagedNames(staging))
        assertArrayEquals("$claim: the partial holds the bytes received", payload.copyOf(prefixBytes), partialOf(staging).readBytes())
    }

    // (a)
    @Test
    fun `a body that breaks after N bytes leaves the partial of N bytes and the sidecar`() {
        val outcome = attempt(FakeOpener(serve(breakingOk(payload, 4000))))
        assertEquals("network: IOException", outcome.failedReason("break after 4000 bytes"))
        assertKept("break after 4000 bytes", 4000)
        val meta = metaOf(staging).readText()
        assertTrue("the sidecar names the ETag: $meta", meta.contains("validator=$TEST_ETAG"))
        assertTrue("the sidecar names the full size: $meta", meta.contains("total=$size"))
    }

    @Test
    fun `every kind of network break-off keeps the partial`() {
        val clock = FakeClock()
        val cancel = CancelFlag()
        val cases: List<Triple<String, String, () -> HttpModelFetcher>> = listOf(
            Triple("read timeout", "timed out") {
                fetcherOf(FakeOpener(serve(reply(200, BreakingStream(payload, 3000, error = SocketTimeoutException("slow")), contentLength = size, etag = TEST_ETAG))))
            },
            Triple("body ended early", "truncated") {
                fetcherOf(FakeOpener(serve(reply(200, BytesStream(payload.copyOf(3000)), contentLength = size, etag = TEST_ETAG))))
            },
            Triple("cancel", "cancelled") {
                val body = BreakingStream(payload, 3000, chunk = 1000)
                val hooked = object : ProbeStream() {
                    override fun fill(b: ByteArray, off: Int, len: Int): Int {
                        if (reads == 4) { cancel.on = true; return 0 }
                        return body.read(b, off, len)
                    }
                }
                fetcherOf(FakeOpener(serve(reply(200, hooked, contentLength = size, etag = TEST_ETAG))), cancelled = cancel.check)
            },
            Triple("stall", "stalled") {
                val body = BreakingStream(payload, 3000, chunk = 1000)
                val hooked = object : ProbeStream() {
                    override fun fill(b: ByteArray, off: Int, len: Int): Int {
                        if (reads == 4) { clock.advance(DownloadLimits().stallTimeoutMillis + 1); return 0 }
                        return body.read(b, off, len)
                    }
                }
                fetcherOf(FakeOpener(serve(reply(200, hooked, contentLength = size, etag = TEST_ETAG))), clock = clock)
            },
        )
        for ((name, reason, build) in cases) {
            partialOf(staging).delete(); metaOf(staging).delete(); cancel.on = false
            assertEquals(name, reason, attemptModel(build(), entry, staging).failedReason(name))
            assertKept(name, 3000)
        }
    }

    // (b)
    @Test
    fun `the next fetch asks for the rest with Range and If-Range on every hop and gets the whole file`() {
        attempt(FakeOpener(serve(breakingOk(payload, 4000)))).failedReason("first attempt")
        val opener = FakeOpener(serve(redirectTo(HttpFixtures.RELEASE_URL)), serve(partialReply(payload, 4000)))
        val file = attempt(opener).fetchedFile("resumed fetch")
        assertArrayEquals("the file is the whole payload", payload, file.readBytes())
        assertEquals(2, opener.requests.size)
        for ((index, request) in opener.requests.withIndex()) {
            assertEquals("hop $index: Range", "bytes=4000-", request.header("Range"))
            assertEquals("hop $index: If-Range", TEST_ETAG, request.header("If-Range"))
            assertEquals("hop $index: Accept is still sent", "application/octet-stream", request.header("Accept"))
        }
        assertEquals("the sidecar is gone once the file is whole", listOf("tiny.download"), stagedNames(staging))
    }

    @Test
    fun `a Last-Modified validator is used when there is no ETag, and a weak ETag is not used`() {
        attempt(FakeOpener(serve(breakingOk(payload, 4000, etag = "W/\"weak\"", lastModified = TEST_LAST_MODIFIED)))).failedReason("first")
        val opener = FakeOpener(serve(partialReply(payload, 4000)))
        attempt(opener).fetchedFile("resumed by date")
        assertEquals(TEST_LAST_MODIFIED, opener.requests[0].header("If-Range"))
    }

    // (c)
    @Test
    fun `a 200 to the range request restarts from zero and the result is correct`() {
        attempt(FakeOpener(serve(breakingOk(payload, 4000)))).failedReason("first attempt")
        val fresh = reply(200, BytesStream(payload), contentLength = size, etag = "\"asset-v2\"")
        val opener = FakeOpener(serve(fresh))
        val file = attempt(opener).fetchedFile("restart")
        assertEquals("bytes=4000-", opener.requests[0].header("Range"))
        assertArrayEquals("only the new bytes, from zero", payload, file.readBytes())
        assertEquals(listOf("tiny.download"), stagedNames(staging))
    }

    @Test
    fun `a 200 to the range request that breaks again keeps a fresh sidecar with the new validator`() {
        seedPartial(staging, payload.copyOf(4000), size)
        attempt(FakeOpener(serve(breakingOk(payload, 2500, etag = "\"asset-v2\"")))).failedReason("restart breaks")
        assertKept("restart breaks", 2500)
        assertTrue("the new validator is recorded", metaOf(staging).readText().contains("validator=\"asset-v2\""))
    }

    // (d)
    @Test
    fun `a 206 that does not continue the same bytes deletes the partial and fails`() {
        val ranges = mapOf(
            "wrong total" to "bytes 4000-19999/20000",
            "wrong end" to "bytes 4000-8999/10000",
            "missing" to null,
            "garbled" to "bytes */10000",
            "not bytes" to "items 4000-9999/10000",
            "unknown total" to "bytes 4000-9999/*",
        )
        // Each wrong start is self-consistent (the body and its length match the range), so only the start check can catch it.
        val replies = ranges.mapValues { (_, range) -> { partialReply(payload, 4000, range) } } + mapOf(
            "start one early" to { partialReply(payload, 3999) },
            "start one late" to { partialReply(payload, 4001) },
            "start at zero" to { partialReply(payload, 0) },
        )
        for ((name, make) in replies) {
            seedPartial(staging, payload.copyOf(4000), size)
            val opener = FakeOpener(serve(make()))
            val reason = attempt(opener).failedReason("206 $name")
            assertEquals("206 $name", "resume refused", reason)
            nothingStaged("206 $name")
        }
    }

    @Test
    fun `a 416 or another status on a resume deletes the partial and fails`() {
        for (status in listOf(416, 404, 500)) {
            seedPartial(staging, payload.copyOf(4000), size)
            assertEquals("http $status", attempt(FakeOpener(serve(reply(status)))).failedReason("status $status"))
            nothingStaged("status $status")
        }
    }

    @Test
    fun `a sidecar whose total is not the pinned size is not resumed`() {
        seedPartial(staging, payload.copyOf(4000), size + 1)
        val opener = FakeOpener(serve(okBytes(payload)))
        attempt(opener).fetchedFile("pin mismatch")
        assertNull("no Range when the sidecar disagrees with the pin", opener.requests[0].header("Range"))
    }

    // (f)
    @Test
    fun `the cap, a refused redirect and a staging write failure delete the partial and the sidecar`() {
        val capped = reply(200, EndlessStream(), etag = TEST_ETAG)
        assertEquals("too large", attempt(FakeOpener(serve(capped))).failedReason("cap"))
        nothingStaged("cap")

        seedPartial(staging, payload.copyOf(4000), size)
        val refused = attempt(FakeOpener(serve(redirectTo("https://evil.example/x"))))
        assertEquals("redirect refused: evil.example", refused.failedReason("refused redirect"))
        nothingStaged("refused redirect")

        val fresh: (File) -> OutputStream = { FailingOutput(it, 1000, OutputFault.WRITE) }
        attemptModel(fetcherOf(FakeOpener(serve(breakingOk(payload, 9000))), openOutput = fresh), entry, staging)
            .thrownIo("write failure on a fresh download")
        nothingStaged("write failure on a fresh download")

        seedPartial(staging, payload.copyOf(4000), size)
        val append: (File) -> OutputStream = { _ ->
            object : OutputStream() {
                override fun write(b: Int) = throw IOException("disk full")
            }
        }
        attemptModel(fetcherOf(FakeOpener(serve(partialReply(payload, 4000))), openAppend = append), entry, staging)
            .thrownIo("write failure on a resumed download")
        nothingStaged("write failure on a resumed download")
    }

    @Test
    fun `a resumed body past the cap deletes the partial`() {
        val small = testEntry(sha256 = entry.sha256, sizeBytes = 0L)
        seedPartial(staging, ByteArray(2_000_000), HttpFixtures.CAP_1MB + 10)
        val body = reply(206, EndlessStream(), contentRange = "bytes 2000000-2097161/2097162", etag = TEST_ETAG)
        assertEquals("too large", attemptModel(fetcherOf(FakeOpener(serve(body))), small, staging).failedReason("resumed past cap"))
        nothingStaged("resumed past cap")
    }

    // (h)
    @Test
    fun `no validator in the first reply means nothing is kept and the next fetch has no Range`() {
        attempt(FakeOpener(serve(breakingOk(payload, 4000, etag = null)))).failedReason("no validator")
        nothingStaged("no validator")
        val opener = FakeOpener(serve(okBytes(payload)))
        attempt(opener).fetchedFile("next fetch")
        assertNull("no Range header", opener.requests[0].header("Range"))
        assertNull("no If-Range header", opener.requests[0].header("If-Range"))
    }

    @Test
    fun `a partial with no sidecar is not resumed`() {
        staging.mkdirs()
        partialOf(staging).writeBytes(payload.copyOf(4000))
        val opener = FakeOpener(serve(okBytes(payload)))
        assertArrayEquals(payload, attempt(opener).fetchedFile("no sidecar").readBytes())
        assertNull(opener.requests[0].header("Range"))
    }

    // (i)
    @Test
    fun `a garbage sidecar is ignored and the fetch starts from zero without throwing`() {
        val garbage = listOf(
            "\u0000\u0001garbage==\n",
            "validator=$TEST_ETAG\ntotal=ten thousand\n",
            "validator=\ntotal=10000\n",
            "total=10000\n",
            "validator=$TEST_ETAG\ntotal=-5\n",
            "x".repeat(100_000),
        )
        for (text in garbage) {
            staging.mkdirs()
            partialOf(staging).writeBytes(payload.copyOf(4000))
            metaOf(staging).writeText(text)
            val opener = FakeOpener(serve(okBytes(payload)))
            val file = attempt(opener).fetchedFile("garbage sidecar ${text.take(20)}")
            assertNull("no Range for a garbage sidecar", opener.requests[0].header("Range"))
            assertArrayEquals(payload, file.readBytes())
            assertFalse("the garbage sidecar is gone", metaOf(staging).exists())
        }
    }

    @Test
    fun `a partial already as long as the whole is not resumed`() {
        seedPartial(staging, payload, size)
        val opener = FakeOpener(serve(okBytes(payload)))
        attempt(opener).fetchedFile("full partial")
        assertNull(opener.requests[0].header("Range"))
    }

    // (j)
    @Test
    fun `progress on a resumed fetch counts the resumed prefix and reports the full size`() {
        seedPartial(staging, payload.copyOf(4000), size)
        val seen = ArrayList<Pair<Long, Long>>()
        val body = reply(206, BytesStream(payload.copyOfRange(4000, payload.size), chunk = 500), contentLength = 6000, contentRange = "bytes 4000-9999/10000")
        val fetcher = fetcherOf(FakeOpener(serve(body)), limits = DownloadLimits(progressStepBytes = 1000L))
        fetcher.fetchModel(entry, staging) { received, total -> seen.add(received to total) }
        assertTrue("reports were made", seen.isNotEmpty())
        assertTrue("every report counts the prefix: $seen", seen.all { it.first > 4000 })
        assertTrue("every total is the full size: $seen", seen.all { it.second == size })
        assertEquals("the last report is the whole file", size to size, seen.last())
    }

    @Test
    fun `an opener failure on a resume keeps the partial for the next try`() {
        seedPartial(staging, payload.copyOf(4000), size)
        assertEquals("network: IOException", attempt(FakeOpener(failWith(IOException("down")))).failedReason("connect fails"))
        assertKept("connect fails", 4000)
    }
}
