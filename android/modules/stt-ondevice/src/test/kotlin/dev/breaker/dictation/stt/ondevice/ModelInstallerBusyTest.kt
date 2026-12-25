package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** A source that takes no more requests for now: the install says how long to wait and keeps what is there. */
class ModelInstallerBusyTest : ModelInstallerUnpackFixture() {

    private class BusyFetcher(private val minutes: Int) : ModelFetcher {
        override fun fetchModel(entry: ModelEntry, stagingDir: File) = ModelFetcher.Result.Busy(minutes)
    }

    private fun busy(store: LocalModelStore, url: String, minutes: Int, sink: MutableList<String> = ArrayList()) = refusedOf(
        ModelInstaller(store, BusyFetcher(minutes), ModelDebugSink { sink.add(it) }, usableSpace = { 1L shl 40 })
            .install(entry().copy(url = url)),
    )

    @Test
    fun `a busy source is refused with its own sentence and the minutes to wait`() {
        val cases = listOf(
            Triple("https://api.github.com/repos/a/b/releases/assets/1", 12, "GitHub is busy. Try again in 12 minutes."),
            Triple("https://home.example/v1/models/files/ab", 3, "Your server is busy. Try again in 3 minutes."),
            Triple("http://192.0.2.7:8080/v1/models/files/ab", 1, "Your server is busy. Try again in 1 minute."),
            Triple("https://api.github.com.home.example/v1/models/files/ab", 2, "Your server is busy. Try again in 2 minutes."),
        )
        for ((url, minutes, sentence) in cases) {
            val sink = ArrayList<String>()
            val refused = busy(newStore(), url, minutes, sink)
            val expected = ModelInstaller.InstallResult.Refused(ModelInstaller.Refusal.SOURCE_BUSY, sentence, waitMinutes = minutes)
            assertEquals(url, expected, refused)
            assertEquals("one line for the developer", 1, sink.size)
        }
    }

    @Test
    fun `a busy source leaves the installed model and the partial download alone`() {
        val store = newStore()
        installedOf(run(tinyBytes, store))
        seedPartial(store.stagingDirectory(), ByteArray(7) { 1 }, entry().sizeBytes)

        busy(store, "https://api.github.com/x", 5)

        assertFilesHold(store, TarFixtures.TINY_FILES) { TarFixtures.contentOf(it, 48) }
        assertEquals("the installed copy", tinyPin, store.installedDigest("tiny"))
        assertEquals("the partial waits for the next try", 7L, partialOf(store.stagingDirectory()).length())
        assertEquals("with its sidecar", true, metaOf(store.stagingDirectory()).isFile)
    }

    @Test
    fun `no other refusal carries minutes`() {
        assertNull(refusedOf(run(TarFixtures.notBzip2())).waitMinutes)
    }
}
