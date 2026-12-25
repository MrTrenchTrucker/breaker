package dev.breaker.server.modelmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bytes of `manifest.json` (the module card, section 5) and the way back after a restart. */
class ManifestTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private val first = PublishedCopy(
        archiveName = "a.tar.bz2",
        sha256 = a,
        sizeBytes = 488343609,
        previousSha256 = null,
        digestSource = DigestSource.GITHUB,
        upstreamRelease = "asr-models",
        upstreamAssetId = 935169431,
        upstreamUpdatedAt = "2026-12-24T15:10:48Z",
        fetchedAt = "2026-12-25T03:00:00Z",
    )
    private val second = first.copy(
        archiveName = "b.tar.bz2",
        sha256 = b,
        previousSha256 = a,
        digestSource = DigestSource.REGISTRY_PIN,
    )
    private val manifest = Manifest(
        generatedAt = "2026-12-25T03:00:01Z",
        models = listOf(second, first),
        fetching = listOf(
            FetchingItem("d.tar.bz2", "2026-12-25T03:00:03Z"),
            FetchingItem("c.tar.bz2", "2026-12-25T03:00:02Z"),
        ),
    )

    private fun text(manifest: Manifest): String = ManifestWriter.bytes(manifest).toString(Charsets.UTF_8)

    private fun read(text: String): Manifest? = ManifestReader.read(text.toByteArray())

    @Test
    fun `the manifest is one line with the members in the order of the card and both lists sorted`() {
        val expected = """{"format":1,"generated_at":"2026-12-25T03:00:01Z","models":[""" +
            """{"archive_name":"a.tar.bz2","sha256":"$a","size_bytes":488343609,"path":"/v1/models/files/$a",""" +
            """"previous_sha256":null,"digest_source":"github","upstream_release":"asr-models",""" +
            """"upstream_asset_id":935169431,"upstream_updated_at":"2026-12-24T15:10:48Z",""" +
            """"fetched_at":"2026-12-25T03:00:00Z"},""" +
            """{"archive_name":"b.tar.bz2","sha256":"$b","size_bytes":488343609,"path":"/v1/models/files/$b",""" +
            """"previous_sha256":"$a","digest_source":"registry_pin","upstream_release":"asr-models",""" +
            """"upstream_asset_id":935169431,"upstream_updated_at":"2026-12-24T15:10:48Z",""" +
            """"fetched_at":"2026-12-25T03:00:00Z"}],"fetching":[""" +
            """{"archive_name":"c.tar.bz2","started_at":"2026-12-25T03:00:02Z"},""" +
            """{"archive_name":"d.tar.bz2","started_at":"2026-12-25T03:00:03Z"}]}"""
        assertEquals(expected, text(manifest))
    }

    @Test
    fun `text from upstream cannot break out of its string and leaves the file ASCII`() {
        val hostile = "\"},{\\\n\u007f\u00e9\ud83d\ude9a"
        val written = text(manifest.copy(models = listOf(first.copy(upstreamUpdatedAt = hostile))))
        assertTrue(written, written.all { it.code in 0x20..0x7E })
        assertEquals(hostile, read(written)?.models?.single()?.upstreamUpdatedAt)
    }

    @Test
    fun `a manifest as large as sync-api hands out is written and one byte more is not`() {
        fun sized(extra: Int) = manifest.copy(generatedAt = "x".repeat(extra))
        val room = ManifestWriter.MAX_BYTES - text(sized(0)).length
        assertEquals(65_536, ManifestWriter.bytes(sized(room)).size)
        assertThrows(IllegalStateException::class.java) { ManifestWriter.bytes(sized(room + 1)) }
    }

    @Test
    fun `what was written is read back`() {
        val sorted = manifest.copy(models = listOf(first, second), fetching = manifest.fetching.reversed())
        assertEquals(sorted, read(text(manifest)))
        val empty = Manifest("2026-12-25T03:00:01Z", emptyList(), emptyList())
        assertEquals(empty, read(text(empty)))
    }

    @Test
    fun `a file this module cannot have written is no manifest`() {
        val good = text(manifest)
        val changes = listOf(
            "\"format\":1" to "\"format\":2",
            "\"generated_at\":\"2026-12-25T03:00:01Z\"" to "\"generated_at\":1",
            "\"sha256\":\"$a\"" to "\"sha256\":\"../../etc/passwd\"",
            "\"previous_sha256\":\"$a\"" to "\"previous_sha256\":\"../a\"",
            "/v1/models/files/$b" to "/v1/models/files/$a",
            "\"archive_name\":\"b.tar.bz2\"" to "\"archive_name\":\"a.tar.bz2\"",
            "\"size_bytes\":488343609" to "\"size_bytes\":0",
            "\"digest_source\":\"github\"" to "\"digest_source\":\"other\"",
            "\"upstream_asset_id\":935169431" to "\"upstream_asset_id\":\"935169431\"",
            "\"started_at\":\"2026-12-25T03:00:02Z\"" to "\"started_at\":null",
            "\"models\":[" to "\"models\":[7,",
            "]}" to "]",
        )
        for ((from, to) in changes) {
            assertTrue("the text holds $from", from in good)
            assertNull("$from as $to", read(good.replaceFirst(from, to)))
        }
        for (text in listOf("", "[]", "{}", "null")) assertNull("the text '$text'", read(text))
    }
}
