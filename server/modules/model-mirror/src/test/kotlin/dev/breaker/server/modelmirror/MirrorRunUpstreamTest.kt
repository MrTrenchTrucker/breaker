package dev.breaker.server.modelmirror

import dev.breaker.server.modelmirror.upstream.AssetDownload
import dev.breaker.server.modelmirror.upstream.FakeGitHub
import dev.breaker.server.modelmirror.upstream.ReleaseLister
import dev.breaker.server.modelmirror.upstream.Reply
import dev.breaker.server.modelmirror.upstream.download
import dev.breaker.server.modelmirror.upstream.release
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The whole module but its main function, from the listing on the wire to the files on the volume. */
class MirrorRunUpstreamTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val github = FakeGitHub()
    private val log = ArrayList<String>()
    private val volume by lazy { Volume(tmp.root.toPath()) }
    private val archives = mapOf(
        SMALL to TarFixtures.archive(TarFixtures.SMALL_SHAPE),
        PARAKEET to TarFixtures.archive(TarFixtures.PARAKEET_SHAPE),
        KEYWORD to TarFixtures.archive(TarFixtures.KEYWORD_SHAPE),
    )

    @After
    fun stop() = github.close()

    private fun mirror() = MirrorRun(
        entries = MirrorRun.mirrorSet(),
        store = MirrorStore(volume.root, HandClock()),
        list = ReleaseLister(github)::assets,
        download = AssetDownload(github)::download,
        check = ArchiveCheck()::check,
        log = { log.add(it) },
    )

    /** Upstream offers the three archives; [reply] makes the answer that carries the bytes of one. */
    private fun offer(reply: (ByteArray) -> Reply) {
        val items = archives.entries.mapIndexed { index, (entry, bytes) ->
            github.download(index + 1L, reply(bytes))
            val digest = TarFixtures.sha256(bytes)
            entry.release to FakeGitHub.assetJson(index + 1L, entry.archiveName, bytes.size.toLong(), digest)
        }
        items.groupBy({ it.first }, { it.second }).entries.forEachIndexed { index, (tag, assets) ->
            github.release(tag, index + 1L, assets)
        }
    }

    @Test
    fun `every archive of the mirror set is published and a second run downloads nothing`() {
        offer { Reply(200, it) }
        val mirror = mirror()
        mirror.run()
        assertEquals(archives.keys.map { "model-mirror ${it.archiveName} ADDED" }, log)
        assertEquals(archives.values.map(::archiveName).toSet(), volume.archives())
        assertEquals("[]", volume.fetching())

        log.clear()
        val asked = github.urls.size
        mirror.run()
        assertEquals(archives.keys.map { "model-mirror ${it.archiveName} UNCHANGED" }, log)
        assertEquals("only listings", emptyList<String>(), github.urls.drop(asked).filter { "/releases/assets/" in it })
    }

    @Test
    fun `the manifest on the disk names an archive while its body streams`() {
        val seen = CopyOnWriteArrayList<String>()
        offer { bytes -> Reply(200, bytes, midBody = { seen.add(runCatching { volume.fetching() }.toString()) }) }
        mirror().run()
        val expected = archives.keys.map {
            """Success([{"archive_name":"${it.archiveName}","started_at":"2026-12-25T03:00:00Z"}])"""
        }
        assertEquals(expected, seen)
    }

    @Test
    fun `whatever fails, a line holds no address and no path`() {
        val mirror = mirror()
        fun assertAll(reason: MirrorReason) {
            mirror.run()
            assertEquals(archives.keys.map { "model-mirror ${it.archiveName} NONE_YET $reason" }, log.takeLast(3))
        }
        offer { Reply(403) }
        assertAll(MirrorReason.UPSTREAM_RATE_LIMITED)
        offer { Reply(500) }
        assertAll(MirrorReason.DOWNLOAD_FAILED)
        // The last byte is another one.
        offer { bytes -> Reply(200, bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }) }
        assertAll(MirrorReason.DIGEST_MISMATCH)
        github.on(FakeGitHub.tagUrl(SMALL.release), FakeGitHub.json("{"))
        mirror.run()
        assertEquals(12, log.size)
        for (line in log) assertFalse(line, "/" in line || "http" in line || "sig" in line)
    }
}
