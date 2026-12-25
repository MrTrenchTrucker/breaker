package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An install that is refused, for whatever is wrong with the new archive or the phone, never costs the installed model. */
class ModelInstallerKeepsInstalledTest : ModelInstallerUnpackFixture() {

    private val second = TarFixtures.tinyArchive { name -> TarFixtures.contentOf("v2-$name", 48) }

    private fun assertFirstStillLoads(store: LocalModelStore, label: String) {
        val loader = ModelLoader(store, StampFactory(StampCalls()), { if (it == "tiny") entry() else null })
        val result = loader.load("tiny")
        assertTrue("$label: expected a loaded model but got $result", result is ModelLoader.LoadResult.Ready)
        assertEquals("$label: the digest", tinyPin, (result as ModelLoader.LoadResult.Ready).model.digest)
        assertFilesHold(store, TarFixtures.TINY_FILES) { TarFixtures.contentOf(it, 48) }
    }

    @Test
    fun `a download that breaks or that the source refuses for now leaves the installed model alone`() {
        val answers = listOf(ModelFetcher.Result.Failed("cut"), ModelFetcher.Result.Busy(3))
        for (answer in answers) {
            val store = newStore()
            installedOf(run(tinyBytes, store))
            val partial = File(store.stagingDirectory(), "tiny.download")
            val fetcher = object : ModelFetcher {
                override fun fetchModel(entry: ModelEntry, stagingDir: File): ModelFetcher.Result {
                    partial.writeText("the first half")
                    return answer
                }
            }
            val installer = ModelInstaller(store, fetcher, usableSpace = { Long.MAX_VALUE })
            refusedOf(installer.install(entry(pin = Fixtures.independentSha256(second), sizeBytes = second.size.toLong())))
            assertFirstStillLoads(store, "$answer")
            assertTrue("$answer: the installer leaves the partial to the fetcher", partial.isFile)
        }
    }

    @Test
    fun `an archive with the right digest that cannot be unpacked leaves the installed model alone`() {
        val store = newStore()
        installedOf(run(tinyBytes, store))
        val refused = refusedOf(run(TarFixtures.notBzip2(), store))
        assertEquals(ModelInstaller.Refusal.EXTRACT_REFUSED, refused.refusal)
        assertFirstStillLoads(store, "damaged archive")
    }

    @Test
    fun `a phone that runs out of space while it unpacks keeps the installed model`() {
        val store = newStore()
        installedOf(run(tinyBytes, store))
        val refused = refusedOf(run(second, store, Seams(space = 0L)))
        assertEquals(ModelInstaller.Refusal.NO_SPACE, refused.refusal)
        assertFirstStillLoads(store, "no space for the unpack")
    }

    @Test
    fun `a phone that cannot write the unpacked files keeps the installed model`() {
        for ((label, seams) in mapOf("write" to Seams(failOutput = true), "rename" to Seams(renameWorks = false))) {
            val store = newStore()
            installedOf(run(tinyBytes, store))
            val refused = refusedOf(run(second, store, seams))
            assertEquals(label, ModelInstaller.Refusal.EXTRACT_FAILED, refused.refusal)
            assertFirstStillLoads(store, label)
        }
    }

    @Test
    fun `the space check does not count the installed copy as free`() {
        val store = newStore()
        installedOf(run(tinyBytes, store))
        val fetcher = ArchiveFetcher(second)
        val pin = Fixtures.independentSha256(second)
        val written = checkNotNull(ExtractionProfiles.forModel("tiny")).limits.maxWrittenBytes
        // One byte short of what the new copy needs beside the installed one.
        val installer = ModelInstaller(store, fetcher, usableSpace = { second.size + written - 1 })
        val refused = refusedOf(installer.install(entry(pin = pin, sizeBytes = second.size.toLong())))
        assertEquals(ModelInstaller.Refusal.NO_SPACE, refused.refusal)
        assertEquals("nothing is asked of the network", 0, fetcher.modelFetches)
        assertFirstStillLoads(store, "one byte short")
    }

    @Test
    fun `what an earlier install left in staging is gone before the space is measured`() {
        val store = newStore()
        installedOf(run(tinyBytes, store))
        val staging = store.stagingDirectory()
        val leftovers = listOf("tiny.next", "tiny.old", "tiny.extracting")
        for (name in leftovers) Fixtures.writeText(File(staging, "$name/files/part"), "left by a stopped install")
        val other = Fixtures.writeText(File(staging, "other.old/model.archive"), "of another model")
        var atTheCheck: List<String>? = null
        val space: (File) -> Long = { atTheCheck = atTheCheck ?: staging.list()!!.sorted(); Long.MAX_VALUE }
        val pin = Fixtures.independentSha256(second)
        installedOf(ModelInstaller(store, ArchiveFetcher(second), usableSpace = space).install(entry(pin = pin, sizeBytes = second.size.toLong())))
        assertEquals("only the other model's copy is there at the check", listOf("other.old"), atTheCheck)
        assertTrue("and it stays", other.isFile)
        assertFalse(File(staging, "tiny.old").exists())
    }
}
