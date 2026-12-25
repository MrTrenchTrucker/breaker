package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.MirrorReason
import dev.breaker.server.modelmirror.MirrorReason.UPSTREAM_BAD_ANSWER
import dev.breaker.server.modelmirror.MirrorReason.UPSTREAM_RATE_LIMITED
import dev.breaker.server.modelmirror.MirrorReason.UPSTREAM_UNREACHABLE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseListerRefusalTest {
    private val github = FakeGitHub()
    private val lister = ReleaseLister(github)
    private val tag = FakeGitHub.tagUrl("asr-models")
    private val firstPage = FakeGitHub.pageUrl(7, 1)
    private val good = FakeGitHub.assetJson(1, "a", 2)

    @After
    fun stop() = github.close()

    private fun assertListingFails(what: String, reason: MirrorReason) {
        assertFails(what, reason) { lister.assets("asr-models") }
    }

    @Test
    fun `twenty full pages are refused and page 21 is not asked`() {
        github.on(tag, FakeGitHub.json("""{"id":7,"assets":[]}"""))
        for (page in 1..MAX_PAGES) {
            val items = (1..100).map { FakeGitHub.assetJson(page * 1000L + it, "file", 1) }
            github.on(FakeGitHub.pageUrl(7, page), FakeGitHub.json(items.joinToString(",", "[", "]")))
        }

        assertListingFails("a release of more pages than are read", UPSTREAM_BAD_ANSWER)
        assertEquals(FakeGitHub.pageUrl(7, 20), github.urls.last())
    }

    @Test
    fun `nineteen full pages and a part of the twentieth are read`() {
        github.release("asr-models", 7, (1..1950).map { FakeGitHub.assetJson(it.toLong(), "file-$it", 1) })

        assertEquals(1950, lister.assets("asr-models").size)
    }

    @Test
    fun `a 403 or a 429 is the rate limit, on the release and on a page`() {
        for (status in listOf(403, 429)) {
            github.release("asr-models", 7, listOf(good))
            github.on(firstPage, FakeGitHub.json("""{"message":"slow down"}""", status))
            assertListingFails("a $status on a page", UPSTREAM_RATE_LIMITED)

            github.on(tag, FakeGitHub.json("""{"message":"slow down"}""", status))
            assertListingFails("a $status on the release", UPSTREAM_RATE_LIMITED)
        }
    }

    @Test
    fun `any other status is a bad answer and a redirect is not followed`() {
        for (status in listOf(201, 301, 404, 500, 503)) {
            // The body alone would pass, so only the status can be what is refused.
            github.release("asr-models", 7, listOf(good))
            github.on(firstPage, Reply(status, "[$good]".toByteArray(), mapOf("Location" to FakeGitHub.pageUrl(8, 1))))
            assertListingFails("a $status on a page", UPSTREAM_BAD_ANSWER)
            assertEquals(firstPage, github.urls.last())
        }
    }

    @Test
    fun `a release answer without its assets or without a usable id is a bad answer`() {
        github.release("asr-models", 7, listOf(good))
        val answers = mapOf(
            "no assets member" to """{"id":7}""",
            "assets that are no list" to """{"id":7,"assets":{}}""",
            "no id" to """{"assets":[]}""",
            "an id in quotes" to """{"id":"7","assets":[]}""",
            "an id of 0" to """{"id":0,"assets":[]}""",
            "a list instead of the release" to "[]",
            "no JSON" to "<html></html>",
        )
        for ((what, text) in answers) {
            github.on(tag, FakeGitHub.json(text))
            assertListingFails(what, UPSTREAM_BAD_ANSWER)
            assertEquals("no page is asked after $what", tag, github.urls.last())
        }
    }

    @Test
    fun `a page that is no list is a bad answer`() {
        github.release("asr-models", 7, listOf(good))
        for (text in listOf("""{"message":"Not Found"}""", "null", "", "[$good", """{"assets":[$good]}""")) {
            github.on(firstPage, FakeGitHub.json(text))
            assertListingFails("the page $text", UPSTREAM_BAD_ANSWER)
        }
    }

    @Test
    fun `one bad item refuses the whole listing`() {
        val broken = mapOf(
            "no object" to "1",
            "no id" to good.replace("\"id\":1,\"name\"", "\"name\""),
            "an id with a fraction" to good.replace("\"id\":1,\"name\"", "\"id\":1.5,\"name\""),
            "an id below 1" to good.replace("\"id\":1,\"name\"", "\"id\":-1,\"name\""),
            "no name" to good.replace("\"name\":\"a\",", ""),
            "a size in quotes" to good.replace("\"size\":2", "\"size\":\"2\""),
            "no size" to good.replace("\"size\":2,", ""),
            "a digest that is a number" to good.replace("\"digest\":null", "\"digest\":5"),
            "no state" to good.replace("\"state\":\"uploaded\",", ""),
            "a state that is null" to good.replace("\"state\":\"uploaded\"", "\"state\":null"),
            "no updated_at" to good.replace(",\"updated_at\":\"2026-12-24T15:10:48Z\"", ""),
        )
        for ((what, item) in broken) {
            if (item == good) throw AssertionError("the change for '$what' did not land")
            github.release("asr-models", 7, listOf(good, item))
            assertListingFails("an item with $what", UPSTREAM_BAD_ANSWER)
        }
    }

    @Test
    fun `an answer over 4 MiB is refused and one of exactly 4 MiB is read`() {
        github.release("asr-models", 7, listOf(good))
        val exact = "[$good]".padEnd(4 * 1024 * 1024)
        github.on(firstPage, FakeGitHub.json(exact))
        assertEquals(1, lister.assets("asr-models").size)

        github.on(firstPage, FakeGitHub.json("$exact "))
        assertListingFails("one byte more", UPSTREAM_BAD_ANSWER)
    }

    @Test
    fun `no answer, or one that breaks off, is unreachable`() {
        github.release("asr-models", 7, listOf(good))
        for (sending in listOf(Sending.NO_ANSWER, Sending.CUT)) {
            github.on(firstPage, Reply(200, "[$good]".toByteArray(), sending = sending))
            assertListingFails("a page with $sending", UPSTREAM_UNREACHABLE)
            github.on(tag, Reply(200, """{"id":7,"assets":[]}""".toByteArray(), sending = sending))
            assertListingFails("a release with $sending", UPSTREAM_UNREACHABLE)
            github.release("asr-models", 7, listOf(good))
        }
    }

    @Test
    fun `an entry without a release makes no request`() {
        for (release in listOf("", " ", "../asr-models", "asr-models/../x", "asr-models?x=1", "ASR", "a".repeat(65))) {
            assertFails("the release '$release'", MirrorReason.UPSTREAM_NAME_MISSING) { lister.assets(release) }
        }
        assertEquals(emptyList<String>(), github.urls)
    }
}
