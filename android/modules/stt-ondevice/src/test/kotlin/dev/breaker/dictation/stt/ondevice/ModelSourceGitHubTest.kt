package dev.breaker.dictation.stt.ondevice

import dev.breaker.dictation.stt.ondevice.SourceFixtures.GITHUB_API
import dev.breaker.dictation.stt.ondevice.SourceFixtures.NEW_SHA
import dev.breaker.dictation.stt.ondevice.SourceFixtures.NOW_SECONDS
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SERVER
import dev.breaker.dictation.stt.ondevice.SourceFixtures.SPEECH_RELEASE_URL
import dev.breaker.dictation.stt.ondevice.SourceFixtures.asset
import dev.breaker.dictation.stt.ondevice.SourceFixtures.newUpload
import dev.breaker.dictation.stt.ondevice.SourceFixtures.refuses
import dev.breaker.dictation.stt.ondevice.SourceFixtures.release
import dev.breaker.dictation.stt.ondevice.SourceFixtures.says
import dev.breaker.shared.models.ModelRegistry
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Looking a model up on GitHub by its archive name, and which file is accepted there. */
class ModelSourceGitHubTest {

    private val model = ModelRegistry.PARAKEET

    private fun ask(step: Step): SourceResult = sourceOf(FakeOpener(step), server = null).resolve(model)

    private fun pin(id: Long, sha256: String, size: Long) =
        SourceResult.Resolved(ResolvedPin("$GITHUB_API/releases/assets/$id", sha256, size, PinSource.GITHUB), fellBack = false)

    @Test
    fun `the release is asked for with GitHub's own headers, no sign-in and both timeouts`() {
        val opener = FakeOpener(newUpload)
        sourceOf(opener, server = null).resolve(model)
        val request = opener.requests.single()
        val headers = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to "breaker-app",
        )
        assertEquals(headers, request.headers)
        assertEquals("connect timeout", 15_000, request.connectTimeoutMillis)
        assertEquals("read timeout", 30_000, request.readTimeoutMillis)
        assertTrue("the address keeps the rule of the first download request", DownloadLimits().isAllowed(URI(request.url), 0))
    }

    @Test
    fun `the file is found by its whole name among the others`() {
        val name = model.archiveName
        val others = listOf("x$name", name.dropLast(1), name.uppercase(), "other.tar.bz2").mapIndexed { i, other -> asset(other, id = i + 1L) }
        val result = ask(says(release(others[0], others[1], asset(), others[2], others[3])))
        assertNewUpload("among four near names", result, fellBack = false)
        assertRefused("near names only", SourceReason.GITHUB_NOT_FOUND, ask(says(release(*others.toTypedArray()))))
        assertRefused("no file at all", SourceReason.GITHUB_NOT_FOUND, ask(says(release())))
    }

    @Test
    fun `an upload that is not finished does not count`() {
        val unfinished = asset(id = 1L, state = "starter")
        assertRefused("unfinished only", SourceReason.GITHUB_NOT_FOUND, ask(says(release(unfinished))))
        assertNewUpload("beside a finished one", ask(says(release(unfinished, asset()))), fellBack = false)
    }

    @Test
    fun `two finished files of one name are refused`() {
        assertRefused("two of one name", SourceReason.GITHUB_BAD_ANSWER, ask(says(release(asset(id = 1L), asset(id = 2L)))))
    }

    @Test
    fun `a digest in capital letters is taken in lower case`() {
        val result = ask(says(release(asset(digest = "\"sha256:${NEW_SHA.uppercase()}\""))))
        assertNewUpload("capital digits", result, fellBack = false)
    }

    @Test
    fun `with no digest the file the registry pins is accepted with the registry's own digest`() {
        for (digest in listOf("null", "\"\"", "\"md5:abc\"")) {
            val known = asset(id = model.assetId, size = model.sizeBytes, digest = digest)
            assertEquals("digest $digest", pin(model.assetId, model.sha256, model.sizeBytes), ask(says(release(known))))
        }
        val absent = asset(id = model.assetId, size = model.sizeBytes).replace("\"digest\"", "\"other\"")
        assertEquals("no digest member", pin(model.assetId, model.sha256, model.sizeBytes), ask(says(release(absent))))
    }

    @Test
    fun `with no usable digest any other file is refused`() {
        val unknown = listOf(
            "another number" to asset(id = model.assetId + 1L, size = model.sizeBytes, digest = "null"),
            "another size" to asset(id = model.assetId, size = model.sizeBytes + 1L, digest = "null"),
        )
        for ((what, file) in unknown) {
            assertRefused(what, SourceReason.GITHUB_NO_CHECKSUM, ask(says(release(file))))
        }
        val unusable = listOf("sha256:", "sha256:${NEW_SHA.dropLast(1)}", "sha256:${NEW_SHA}0", "SHA256:$NEW_SHA", "sha512:$NEW_SHA", NEW_SHA, " sha256:$NEW_SHA")
        for (digest in unusable) {
            assertRefused("digest '$digest'", SourceReason.GITHUB_NO_CHECKSUM, ask(says(release(asset(digest = "\"$digest\"")))))
        }
    }

    @Test
    fun `GitHub's digest counts even for the file the registry pins`() {
        val known = asset(id = model.assetId, size = model.sizeBytes)
        assertEquals(pin(model.assetId, NEW_SHA, model.sizeBytes), ask(says(release(known))))
    }

    @Test
    fun `a file up to five quarters of the pinned size is accepted and one byte more is refused`() {
        val largest = 610_314_863L
        assertEquals("the ceiling itself", pin(SourceFixtures.NEW_ID, NEW_SHA, largest), ask(says(release(asset(size = largest)))))
        assertRefused("one byte more", SourceReason.GITHUB_TOO_LARGE, ask(says(release(asset(size = largest + 1L)))))
        assertRefused("an empty file", SourceReason.GITHUB_BAD_ANSWER, ask(says(release(asset(size = 0L)))))
    }

    @Test
    fun `a busy GitHub is told with the minutes to its reset`() {
        for (status in listOf(403, 429)) {
            val atReset = reply(status, ThrowIfRead("the body"), rateLimitRemaining = "0", rateLimitReset = (NOW_SECONDS + 1_501L).toString())
            assertRefused("status $status, 1501 seconds to the reset", SourceReason.GITHUB_BUSY, ask(serve(atReset)), waitMinutes = 26)
            val named = reply(status, ThrowIfRead("the body"), rateLimitRemaining = "7", retryAfter = "121")
            assertRefused("status $status with Retry-After", SourceReason.GITHUB_BUSY, ask(serve(named)), waitMinutes = 3)
            assertRefused("status $status with no time", SourceReason.GITHUB_BUSY, ask(refuses(status)), waitMinutes = 60)
        }
    }

    @Test
    fun `a GitHub that gives no answer is unreachable`() {
        for (problem in listOf(SocketTimeoutException("slow"), IOException("cut"), SecurityException("not allowed"))) {
            assertRefused(problem.javaClass.simpleName, SourceReason.GITHUB_UNREACHABLE, ask(failWith(problem)))
        }
        assertRefused("a break in the body", SourceReason.GITHUB_UNREACHABLE, ask(serve(reply(200, FailingStream(10, IOException("cut"))))))
        assertRefused("not HTTP", SourceReason.GITHUB_UNREACHABLE, ask(serve(reply(-1))))
    }

    @Test
    fun `a missing release is not found and every other status is a bad answer`() {
        assertRefused("404", SourceReason.GITHUB_NOT_FOUND, ask(refuses(404)))
        for (status in listOf(201, 204, 301, 302, 304, 400, 401, 410, 500, 503)) {
            assertRefused("status $status", SourceReason.GITHUB_BAD_ANSWER, ask(refuses(status)))
        }
        for (text in listOf("", "<html>", "{}", "[]", release("7"))) {
            assertRefused("body '$text'", SourceReason.GITHUB_BAD_ANSWER, ask(says(text)))
        }
    }

    @Test
    fun `a listing of 2 MiB is read and one byte more is refused, declared or not`() {
        val text = release(asset())
        val largest = (text + " ".repeat(2_097_152 - text.length)).toByteArray()
        assertNewUpload("2 MiB", ask(serve(okBytes(largest, declare = false))), fellBack = false)
        assertRefused("not declared", SourceReason.GITHUB_BAD_ANSWER, ask(serve(okBytes(largest + ' '.code.toByte(), declare = false))))
        val declared = reply(200, ThrowIfRead("a body declared too large"), contentLength = 2_097_153L)
        assertRefused("declared", SourceReason.GITHUB_BAD_ANSWER, ask(serve(declared)))
    }

    @Test
    fun `an entry that names no release makes no request to GitHub`() {
        for (release in listOf("", " ")) {
            val opener = FakeOpener()
            val result = sourceOf(opener, server = null).resolve(model.copy(release = release))
            assertRefused("release '$release'", SourceReason.GITHUB_NOT_FOUND, result)
            assertEquals("release '$release'", 0, opener.requests.size)
        }
    }

    @Test
    fun `after a fall back GitHub's own refusal is the answer`() {
        val opener = FakeOpener(refuses(503), refuses(404))
        assertRefused("both refuse", SourceReason.GITHUB_NOT_FOUND, sourceOf(opener, SERVER).resolve(model))
        assertEquals("the server, then GitHub", listOf(SourceFixtures.MANIFEST_URL, SPEECH_RELEASE_URL), opener.urls())
    }
}
