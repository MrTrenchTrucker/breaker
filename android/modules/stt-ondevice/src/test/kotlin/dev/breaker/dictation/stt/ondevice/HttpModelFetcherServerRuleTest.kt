package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The fetcher and the user's own server: which address may be asked, what is sent, and how a refusal ends. */
class HttpModelFetcherServerRuleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var staging: File

    private val payload = ByteArray(5000) { (it % 251).toByte() }
    private val size = payload.size.toLong()
    private val server = "http://box.example:8445"
    private val onServer = "$server/v1/models/files/${"a".repeat(64)}"
    private val plainHeaders = setOf("Accept", "Accept-Encoding", "User-Agent")

    @Before
    fun setUp() {
        staging = tmp.newFolder("staging")
    }

    private fun fetch(opener: FakeOpener, url: String = onServer, origin: String? = server): Attempt =
        attemptModel(fetcherOf(opener, endpoint = { origin }), testEntry(url = url, sizeBytes = size), staging)

    private fun nothingStaged(claim: String) = assertEquals("$claim: nothing is left in staging", emptyList<String>(), stagedNames(staging))

    @Test
    fun `a file on the own server is fetched over plain http with no credential`() {
        val opener = FakeOpener(serve(okBytes(payload)))
        assertArrayEquals(payload, fetch(opener).fetchedFile("a file on the own server").readBytes())
        assertEquals("one request, to the address itself", listOf(onServer), opener.requests.map { it.url })
        assertEquals("the headers sent", plainHeaders, opener.requests[0].headers.keys)
        assertEquals("the binary stream is asked for", "application/octet-stream", opener.requests[0].header("Accept"))
    }

    @Test
    fun `an address of a third origin is refused before anything is opened`() {
        val third = listOf(
            "http://other.example:8445/v1/models/files/x", "https://other.example/x", "http://box.example/x", "http://box.example:8446/x",
            "https://box.example:8445/x", "http://box.example.other.example:8445/x", "http://user@box.example:8445/x",
            "http://api.github.com/x", "https://github.com/x", "https://release-assets.githubusercontent.com/x", "file:///etc/hosts",
        )
        for (url in third) {
            val opener = FakeOpener(serve(okBytes(payload)))
            val reason = fetch(opener, url).failedReason("address $url")
            assertTrue("address $url: reason '$reason'", reason.startsWith("address refused: "))
            assertEquals("address $url: no request", 0, opener.requests.size)
        }
    }

    @Test
    fun `plain http is refused when the server is https, not set or not usable`() {
        for (origin in listOf("https://box.example:8445", "https://box.example", null, "", "box.example:8445")) {
            val opener = FakeOpener(serve(okBytes(payload)))
            assertEquals("origin '$origin'", "address refused: box.example", fetch(opener, origin = origin).failedReason("origin '$origin'"))
            assertEquals("origin '$origin': no request", 0, opener.requests.size)
        }
    }

    @Test
    fun `the address of the server is read again for every fetch`() {
        var origin: String? = server
        val opener = FakeOpener(serve(okBytes(payload)), serve(okBytes(payload)))
        val fetcher = fetcherOf(opener, endpoint = { origin })
        attemptModel(fetcher, testEntry(url = onServer), staging).fetchedFile("while it is the server")
        origin = "http://other.example:8445"
        assertEquals("address refused: box.example", attemptModel(fetcher, testEntry(url = onServer), staging).failedReason("after the change"))
        assertEquals("only the first fetch made a request", 1, opener.requests.size)
    }

    @Test
    fun `no redirect of the server is followed, wherever it leads`() {
        val targets = listOf(HttpFixtures.RELEASE_URL, HttpFixtures.ASSET_URL, "$server/elsewhere", "/elsewhere", "https://other.example/x", null)
        for (status in listOf(300, 301, 302, 303, 304, 305, 307, 308)) {
            for (target in targets) {
                seedPartial(staging, payload.copyOf(2000), size)
                val opener = FakeOpener(serve(redirectTo(target, status)), serve(okBytes(payload)))
                assertEquals("status $status to $target", "redirect refused", fetch(opener).failedReason("status $status to $target"))
                assertEquals("status $status to $target: one request", 1, opener.requests.size)
                nothingStaged("status $status to $target")
            }
        }
    }

    @Test
    fun `with a server set a GitHub address keeps the GitHub rule`() {
        val followed = FakeOpener(serve(redirectTo(HttpFixtures.RELEASE_URL)), serve(okBytes(payload)))
        fetch(followed, HttpFixtures.ASSET_URL).fetchedFile("a GitHub redirect to the asset host")
        assertEquals(listOf(HttpFixtures.ASSET_URL, HttpFixtures.RELEASE_URL), followed.requests.map { it.url })
        for (request in followed.requests) assertEquals("the headers sent", plainHeaders, request.headers.keys)

        for (target in listOf("$server/x", "https://other.example/x", HttpFixtures.ASSET_URL)) {
            val opener = FakeOpener(serve(redirectTo(target)), serve(okBytes(payload)))
            val reason = fetch(opener, HttpFixtures.ASSET_URL).failedReason("a GitHub redirect to $target")
            assertTrue("a GitHub redirect to $target: reason '$reason'", reason.startsWith("redirect refused: "))
            assertEquals("a GitHub redirect to $target: one request", 1, opener.requests.size)
        }
    }

    @Test
    fun `a 429 of the server is Busy with its minutes and keeps the partial for the next try`() {
        for ((retryAfter, minutes) in listOf("61" to 2, "17" to 1, null to 1)) {
            seedPartial(staging, payload.copyOf(2000), size)
            val opener = FakeOpener(serve(reply(429, contentType = "application/json", retryAfter = retryAfter)))
            assertEquals("Retry-After $retryAfter", ModelFetcher.Result.Busy(minutes), fetch(opener).result)
            assertEquals("Retry-After $retryAfter: one request", 1, opener.requests.size)
            assertEquals("Retry-After $retryAfter", listOf("tiny.download", "tiny.download.meta"), stagedNames(staging))
        }
        val next = FakeOpener(serve(partialReply(payload, 2000)))
        assertArrayEquals("the next try ends with the whole file", payload, fetch(next).fetchedFile("the next try").readBytes())
        assertEquals("Range", "bytes=2000-", next.requests[0].header("Range"))
        assertEquals("If-Range", TEST_ETAG, next.requests[0].header("If-Range"))
        assertEquals("the headers of a resume", plainHeaders + setOf("Range", "If-Range"), next.requests[0].headers.keys)
    }

    @Test
    fun `a 403 of the server is the plain failure http 403 with one request and no partial left`() {
        seedPartial(staging, payload.copyOf(2000), size)
        val opener = FakeOpener(serve(reply(403, rateLimitRemaining = "0", retryAfter = "61")), serve(okBytes(payload)))
        assertEquals("http 403", fetch(opener).failedReason("a 403 of the server"))
        assertEquals("one request", 1, opener.requests.size)
        nothingStaged("a 403 of the server")
    }
}
