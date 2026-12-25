package dev.breaker.dictation.stt.ondevice

import dev.breaker.dictation.stt.ondevice.SourceFixtures.MANIFEST_URL
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SERVER
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SERVER_SHA
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SPEECH_RELEASE_URL
import dev.breaker.dictation.stt.ondevice.SourceFixtures.copy
import dev.breaker.dictation.stt.ondevice.SourceFixtures.fetching
import dev.breaker.dictation.stt.ondevice.SourceFixtures.manifest
import dev.breaker.dictation.stt.ondevice.SourceFixtures.newUpload
import dev.breaker.dictation.stt.ondevice.SourceFixtures.refuses
import dev.breaker.dictation.stt.ondevice.SourceFixtures.says
import dev.breaker.shared.models.ModelRegistry
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which source a download gets: the user's own server first, GitHub only when that server cannot help. */
class ModelSourceTest {

    private val model = ModelRegistry.PARAKEET

    private fun serverPin(origin: String = SERVER) =
        ResolvedPin("$origin/v1/models/files/$SERVER_SHA", SERVER_SHA, 488_000_000L, PinSource.SERVER)

    @Test
    fun `with no server a file uploaded again under the same name is found and pinned by its new digest`() {
        val opener = FakeOpener(newUpload)
        val result = sourceOf(opener, server = null).resolve(model)
        assertNewUpload("the pinned asset is gone, the new one has the name", result, fellBack = false)
        assertEquals("one request, for the release", listOf(SPEECH_RELEASE_URL), opener.urls())
    }

    @Test
    fun `with a server its own copy is used and GitHub is not asked`() {
        val other = copy(name = "other.tar.bz2", sha256 = "ab".repeat(32))
        val opener = FakeOpener(says(manifest(listOf(other, copy()))))
        assertEquals(SourceResult.Resolved(serverPin(), fellBack = false), sourceOf(opener, SERVER).resolve(model))
        assertEquals("one request, for the manifest", listOf(MANIFEST_URL), opener.urls())
    }

    @Test
    fun `the manifest is asked for with an Accept header only and with both timeouts`() {
        val opener = FakeOpener(says(manifest(listOf(copy()))))
        sourceOf(opener, SERVER).resolve(model)
        val request = opener.requests.single()
        assertEquals("no sign-in and no cookie", mapOf("Accept" to "application/json"), request.headers)
        assertEquals("connect timeout", 15_000, request.connectTimeoutMillis)
        assertEquals("read timeout", 30_000, request.readTimeoutMillis)
    }

    @Test
    fun `a blank address, no address and settings that cannot be read all mean GitHub without a fall back`() {
        for (address in listOf(null, "", "  ")) {
            val opener = FakeOpener(newUpload)
            assertNewUpload("address '$address'", sourceOf(opener, address).resolve(model), fellBack = false)
        }
        val unreadable = ModelSource({ throw IllegalStateException("settings") }, FakeOpener(newUpload), { 0L })
        assertNewUpload("the settings cannot be read", unreadable.resolve(model), fellBack = false)
    }

    @Test
    fun `an address with a path or a slash at its end is cut to the server itself`() {
        for (address in listOf("$SERVER/", "$SERVER//", "$SERVER/breaker/", "$SERVER?x=1", "$SERVER#x", " $SERVER ")) {
            val opener = FakeOpener(says(manifest(listOf(copy()))))
            assertEquals("address '$address'", SourceResult.Resolved(serverPin(), false), sourceOf(opener, address).resolve(model))
            assertEquals("address '$address'", listOf(MANIFEST_URL), opener.urls())
        }
        for (origin in listOf("http://192.0.2.7:8080", "http://my_box", "HTTP://Box.example")) {
            val opener = FakeOpener(says(manifest(listOf(copy()))))
            assertEquals("origin '$origin'", SourceResult.Resolved(serverPin(origin), false), sourceOf(opener, origin).resolve(model))
        }
    }

    @Test
    fun `an address that is no plain web address is not opened and GitHub is used`() {
        for (address in listOf("breaker.example", "file:///etc/hosts", "https://", "https:///x", "https://user@breaker.example", "ftp://breaker.example")) {
            val opener = FakeOpener(newUpload)
            assertNewUpload("address '$address'", sourceOf(opener, address).resolve(model), fellBack = true)
            assertEquals("address '$address'", listOf(SPEECH_RELEASE_URL), opener.urls())
        }
    }

    @Test
    fun `a server that gives no answer falls back to GitHub`() {
        val problems = listOf(
            ConnectException("refused"), UnknownHostException("name"), SocketTimeoutException("slow"), IOException("cut"),
            IllegalArgumentException("an address the platform cannot use"),
        )
        for (problem in problems) {
            val opener = FakeOpener(failWith(problem), newUpload)
            val result = sourceOf(opener, SERVER).resolve(model)
            assertNewUpload(problem.javaClass.simpleName, result, fellBack = true)
            assertEquals(problem.javaClass.simpleName, listOf(MANIFEST_URL, SPEECH_RELEASE_URL), opener.urls())
        }
        val notHttp = FakeOpener(serve(reply(-1)), newUpload)
        assertNewUpload("a reply that is not HTTP", sourceOf(notHttp, SERVER).resolve(model), fellBack = true)
    }

    @Test
    fun `an answer that breaks off or ends early falls back to GitHub`() {
        val broken = CloseCounter(FailingStream(10, IOException("cut")))
        val opener = FakeOpener(serve(reply(200, broken)), newUpload)
        assertNewUpload("the connection broke", sourceOf(opener, SERVER).resolve(model), fellBack = true)
        assertEquals("the broken answer was closed", 1, broken.closes)

        val text = manifest(listOf(copy())).toByteArray()
        val short = FakeOpener(serve(reply(200, BytesStream(text), contentLength = text.size + 1L)), newUpload)
        assertNewUpload("one byte is missing", sourceOf(short, SERVER).resolve(model), fellBack = true)
    }

    @Test
    fun `an answer that trickles in for more than a minute counts as none`() {
        for ((millisPerRead, inTime) in listOf(20_000L to true, 20_001L to false)) {
            val clock = FakeClock()
            val text = manifest(listOf(copy())).toByteArray()
            // Three reads bring the text, a fourth would bring the end.
            val slow = object : ProbeStream() {
                private val inner = BytesStream(text, text.size / 3 + 1)
                override fun fill(b: ByteArray, off: Int, len: Int): Int {
                    if (reads <= 3) clock.advance(millisPerRead)
                    return inner.read(b, off, len)
                }
            }
            val opener = FakeOpener(serve(reply(200, slow)), newUpload)
            val result = sourceOf(opener, SERVER, clock).resolve(model)
            if (inTime) {
                assertEquals("60 seconds are allowed", SourceResult.Resolved(serverPin(), false), result)
            } else {
                assertNewUpload("more than 60 seconds", result, fellBack = true)
                assertEquals("it stopped reading", 3, slow.reads)
            }
        }
    }

    @Test
    fun `a server without the route or with a fault of its own falls back to GitHub`() {
        for (status in listOf(404, 500, 502, 503, 599)) {
            val opener = FakeOpener(refuses(status), newUpload)
            assertNewUpload("status $status", sourceOf(opener, SERVER).resolve(model), fellBack = true)
        }
    }

    @Test
    fun `a busy server is told with its minutes and GitHub is not asked`() {
        for ((header, minutes) in listOf("61" to 2, "60" to 1, null to 1, "soon" to 1)) {
            val opener = FakeOpener(serve(reply(429, retryAfter = header)))
            assertRefused("Retry-After '$header'", SourceReason.SERVER_BUSY, sourceOf(opener, SERVER).resolve(model), minutes)
            assertEquals("Retry-After '$header'", 1, opener.requests.size)
        }
    }

    @Test
    fun `an answer the phone cannot use is refused and GitHub is not asked`() {
        for (status in listOf(201, 204, 206, 301, 302, 304, 307, 400, 401, 403, 410)) {
            val opener = FakeOpener(refuses(status))
            assertRefused("status $status", SourceReason.SERVER_BAD_ANSWER, sourceOf(opener, SERVER).resolve(model))
            assertEquals("status $status", 1, opener.requests.size)
        }
        for (text in listOf("", "<html>", "{}", manifest(listOf(copy(size = "0"))), manifest(listOf(copy(), copy())))) {
            assertRefused("body '$text'", SourceReason.SERVER_BAD_ANSWER, sourceOf(FakeOpener(says(text)), SERVER).resolve(model))
        }
    }

    @Test
    fun `a manifest of 65536 bytes is read and one byte more is refused, declared or not`() {
        val text = manifest(listOf(copy()))
        val largest = (text + " ".repeat(65_536 - text.length)).toByteArray()
        val fits = FakeOpener(serve(okBytes(largest, declare = false)))
        assertEquals(SourceResult.Resolved(serverPin(), false), sourceOf(fits, SERVER).resolve(model))

        val over = FakeOpener(serve(okBytes(largest + ' '.code.toByte(), declare = false)))
        assertRefused("not declared", SourceReason.SERVER_BAD_ANSWER, sourceOf(over, SERVER).resolve(model))

        val declared = FakeOpener(serve(reply(200, ThrowIfRead("a body declared too large"), contentLength = 65_537L)))
        assertRefused("declared", SourceReason.SERVER_BAD_ANSWER, sourceOf(declared, SERVER).resolve(model))

        val endless = EndlessStream()
        val result = sourceOf(FakeOpener(serve(reply(200, endless))), SERVER).resolve(model)
        assertRefused("endless", SourceReason.SERVER_BAD_ANSWER, result)
        assertTrue("it read ${endless.bytesServed} bytes", endless.bytesServed <= 65_536L + 16_384L)
    }

    @Test
    fun `a server that is downloading the model makes the phone wait and never fall back`() {
        val opener = FakeOpener(says(manifest(fetching = listOf(fetching("other.tar.bz2"), fetching()))))
        assertRefused("fetching", SourceReason.SERVER_FETCHING, sourceOf(opener, SERVER).resolve(model))
        assertEquals("no request to GitHub", listOf(MANIFEST_URL), opener.urls())
    }

    @Test
    fun `a copy the server holds is used while a newer one is being fetched`() {
        val opener = FakeOpener(says(manifest(listOf(copy()), listOf(fetching()))))
        assertEquals(SourceResult.Resolved(serverPin(), false), sourceOf(opener, SERVER).resolve(model))
    }

    @Test
    fun `a server that neither holds nor fetches the model falls back to GitHub`() {
        val others = manifest(listOf(copy(name = "other.tar.bz2")), listOf(fetching("third.tar.bz2")))
        for (text in listOf(manifest(), others)) {
            val opener = FakeOpener(says(text), newUpload)
            assertNewUpload("manifest $text", sourceOf(opener, SERVER).resolve(model), fellBack = true)
        }
    }

    @Test
    fun `a model that is not offered for download makes no request`() {
        for (server in listOf(null, SERVER)) {
            val opener = FakeOpener()
            val result = sourceOf(opener, server).resolve(model.copy(hosted = false))
            assertRefused("server '$server'", SourceReason.NOT_HOSTED, result)
            assertEquals("server '$server'", 0, opener.requests.size)
        }
    }

    @Test
    fun `the keyword model takes the same path`() {
        val keyword = ModelRegistry.KWS_GIGASPEECH_3M
        val served = FakeOpener(says(manifest(listOf(copy(), copy(name = keyword.archiveName, sha256 = "ab".repeat(32), size = "17000000")))))
        val pin = ResolvedPin("$SERVER/v1/models/files/" + "ab".repeat(32), "ab".repeat(32), 17_000_000L, PinSource.SERVER)
        assertEquals("from the server", SourceResult.Resolved(pin, false), sourceOf(served, SERVER).resolve(keyword))

        val asset = SourceFixtures.asset(keyword.archiveName, keyword.assetId, keyword.sizeBytes, digest = "null")
        val gitHub = FakeOpener(says(SourceFixtures.release(asset)))
        val known = ResolvedPin(keyword.url, keyword.sha256, keyword.sizeBytes, PinSource.GITHUB)
        assertEquals("from GitHub", SourceResult.Resolved(known, false), sourceOf(gitHub, null).resolve(keyword))
        assertEquals("its own release", listOf("${SourceFixtures.GITHUB_API}/releases/tags/kws-models"), gitHub.urls())
    }

    @Test
    fun `the address is read again for every model`() {
        var address: String? = SERVER
        val opener = FakeOpener(says(manifest(listOf(copy()))), newUpload)
        val source = ModelSource({ address }, opener, { 0L })
        assertEquals("the server is set", SourceResult.Resolved(serverPin(), false), source.resolve(model))
        address = null
        assertNewUpload("the server was taken away", source.resolve(model), fellBack = false)
    }
}
