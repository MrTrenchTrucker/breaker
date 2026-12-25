package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.UpstreamAsset
import dev.breaker.shared.models.ModelRegistry
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseListerTest {
    private val github = FakeGitHub()
    private val lister = ReleaseLister(github)

    @After
    fun stop() = github.close()

    private fun items(ids: IntRange): List<String> = ids.map { FakeGitHub.assetJson(it.toLong(), "file-$it", 10L * it) }

    @Test
    fun `the real answer of the speech release is read whole`() {
        github.on(FakeGitHub.tagUrl("asr-models"), FakeGitHub.json(upstreamFixture("asr-models-release.json")))
        github.on(FakeGitHub.pageUrl(130628817, 1), FakeGitHub.json(upstreamFixture("asr-models-assets.json")))

        val found = lister.assets("asr-models").associateBy { it.name }

        assertEquals(
            "the archive that was uploaded again",
            UpstreamAsset(
                id = 935169431,
                name = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
                size = 488343609,
                digest = "sha256:daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8",
                updatedAt = "2026-12-24T15:10:48Z",
                state = "uploaded",
            ),
            found.getValue(ModelRegistry.PARAKEET.archiveName),
        )
        val small = found.getValue(ModelRegistry.SMALL.archiveName)
        assertEquals("an asset GitHub gives no digest for", null, small.digest)
        assertEquals(ModelRegistry.SMALL.sizeBytes, small.size)
        assertEquals("an upload that never ended is listed with its state", "starter", found.getValue("sherpa-onnx-whisper-large.tar.bz2").state)
        assertEquals(ModelRegistry.ALL.map { it.archiveName }.toSet() + "sherpa-onnx-whisper-large.tar.bz2", found.keys)
    }

    @Test
    fun `two pages are joined in their order`() {
        github.release("asr-models", 7, items(1..130))

        assertEquals((1L..130L).toList(), lister.assets("asr-models").map { it.id })
        assertEquals(
            listOf(FakeGitHub.tagUrl("asr-models"), FakeGitHub.pageUrl(7, 1), FakeGitHub.pageUrl(7, 2)),
            github.urls,
        )
    }

    @Test
    fun `a full last page is followed by one more call`() {
        github.release("kws-models", 8, items(1..100))

        assertEquals(100, lister.assets("kws-models").size)
        assertEquals(FakeGitHub.pageUrl(8, 2), github.urls.last())
    }

    @Test
    fun `a release with no assets is an empty listing`() {
        github.release("asr-models", 7, emptyList())

        assertEquals(emptyList<UpstreamAsset>(), lister.assets("asr-models"))
    }

    @Test
    fun `an asset that moved to the next page is listed once`() {
        github.release("asr-models", 7, items(1..100) + items(100..103))

        assertEquals((1L..103L).toList(), lister.assets("asr-models").map { it.id })
    }

    @Test
    fun `an asset without the digest member has no digest`() {
        val item = """{"id":1,"name":"a","size":2,"state":"uploaded","updated_at":"2026-12-24T15:10:48Z"}"""
        github.release("asr-models", 7, listOf(item))

        assertEquals(null, lister.assets("asr-models").single().digest)
    }

    @Test
    fun `every call sends the headers of the card and nothing that signs in`() {
        github.release("asr-models", 7, items(1..3))
        lister.assets("asr-models")

        assertEquals(2, github.received.size)
        for (headers in github.received) {
            assertEquals("application/vnd.github+json", headers["accept"])
            assertEquals("2022-11-28", headers["x-github-api-version"])
            assertEquals("breaker-model-mirror", headers["user-agent"])
            assertEquals("a header beyond the known ones", emptySet<String>(), headers.keys - KNOWN_HEADERS)
        }
        for (request in github.asked) {
            assertEquals(Duration.ofSeconds(15), request.connectTimeout)
            assertEquals(Duration.ofSeconds(60), request.readTimeout)
        }
    }

    private companion object {
        // The last two are the connection's own.
        val KNOWN_HEADERS = setOf("accept", "x-github-api-version", "user-agent", "host", "connection")
    }
}
