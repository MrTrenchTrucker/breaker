package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** What a phone with much room left has free, 64 GiB. The check adds the size of a leftover download to it. */
internal const val FREE_BYTES = 64L * 1024 * 1024 * 1024

/** The end of the process at one step. It is an Error, so no clean-up of the code under test runs after it. */
internal class Killed(step: String) : Error("the process ended before: $step")

/**
 * Every step of an install that changes something in the models folder, in order. Step number [at] goes wrong, by its
 * own failure or, with [kill], by the end of the process right before it. Zero lets every step pass.
 */
internal class Steps(private val at: Int = 0, private val kill: Boolean = false) {
    val seen = ArrayList<String>()

    /** False when this step must fail. */
    fun passes(step: String): Boolean {
        seen.add(step)
        if (seen.size != at) return true
        if (kill) throw Killed(step)
        return false
    }

    private fun must(step: String) {
        if (!passes(step)) throw IOException("made to fail: $step")
    }

    fun store(root: File) = LocalModelStore(
        root,
        remove = { passes("remove ${it.name}") && it.deleteRecursively() },
        beforeMove = { must("put the stamp in its place") },
        rename = { from, to -> passes("rename ${from.name} to ${to.name}") && from.renameTo(to) },
        sync = { must("sync ${it.name}") },
    )

    private fun extractor() = ModelExtractor(
        usableSpace = { Long.MAX_VALUE },
        openOutput = { must("write ${it.name}"); FileOutputStream(it) },
        syncFile = { must("sync an unpacked file") },
        rename = { from, to -> passes("rename the unpacked files") && from.renameTo(to) },
    )

    /** The download, and the move of the downloaded file into the new copy. */
    private fun fetcher(archive: ByteArray) = object : ModelFetcher {
        override fun fetchModel(entry: ModelEntry, stagingDir: File): ModelFetcher.Result {
            must("download")
            val staged = object : File(stagingDir, "${entry.id}.download") {
                override fun renameTo(dest: File): Boolean = passes("move the download into ${dest.parentFile!!.name}") && super.renameTo(dest)
            }
            staged.writeBytes(archive)
            return ModelFetcher.Result.Fetched(staged)
        }
    }

    fun installer(store: LocalModelStore, archive: ByteArray, sink: MutableList<String> = ArrayList()) = ModelInstaller(
        store,
        fetcher(archive),
        ModelDebugSink { sink.add(it) },
        extractor(),
        digestOf = { if (passes("measure ${it.name}")) ModelIntegrity.sha256(it) else null },
        usableSpace = { FREE_BYTES },
    )
}

/**
 * Wraps the downloaded file so that, right before it is moved into the new copy, [plant] gets the path of the
 * verified marker beside it. By default a folder goes there, and no marker can be written.
 */
internal fun beforeTheMarker(plant: (File) -> Unit = { it.mkdirs() }): (File) -> File = { real ->
    object : File(real.path) {
        override fun renameTo(dest: File): Boolean {
            plant(File(dest.parentFile, LocalModelStore.VERIFIED_FILE))
            return super.renameTo(dest)
        }
    }
}

/** Recognizers that decode nothing, and how many were made and released. */
internal class Engines : SherpaRecognizerFactory {
    var made = 0
    var released = 0

    /** Runs while the engine opens the files. */
    var whileOpening: () -> Unit = {}

    override fun create(model: SherpaModel): SherpaRecognizer {
        made++
        whileOpening()
        return object : SherpaRecognizer {
            override fun decode(pcm: FloatArray, sampleRateHz: Int) = SherpaTranscript("", emptyList(), "en")

            override fun release() {
                released++
            }
        }
    }
}

/** Two versions of one small model, and what a process that starts afterwards finds of them on the disk. */
abstract class ModelSwapFixture : ModelInstallerUnpackFixture() {

    internal val newBytes = TarFixtures.tinyArchive { name -> TarFixtures.contentOf("v2-$name", 64) }
    internal val newPin = Fixtures.independentSha256(newBytes)

    /** The entry of the second version, as a server that offers an update gives it. */
    internal val update = entry(pin = newPin, sizeBytes = newBytes.size.toLong())

    /** A models folder in which the first version is installed. */
    internal fun rootWithOld(): File {
        val root = tmp.newFolder()
        installedOf(run(tinyBytes, LocalModelStore(root)))
        return root
    }

    /** Installs the second version on [store] with every step passing; [step] names the case in a failure. */
    internal fun updateOn(store: LocalModelStore, step: String = "update") {
        val sink = ArrayList<String>()
        val result = Steps().installer(store, newBytes, sink).install(update)
        assertEquals("$step: the next install, sink $sink", ModelInstaller.InstallResult.Installed("tiny", newPin), result)
    }

    /** The loader of an app whose registry pins the first version. */
    internal fun loaderOn(store: LocalModelStore, engines: SherpaRecognizerFactory = Engines(), sink: MutableList<String> = ArrayList()) =
        ModelLoader(store, engines, { if (it == "tiny") entry() else null }, ModelDebugSink { sink.add(it) })

    /**
     * Loads "tiny" from [store], by default a new one on [root] as the next start of the app makes it. The load must
     * be ready and every file whole. Answers the digest of the copy that loaded.
     */
    internal fun loadedFrom(root: File, step: String, store: LocalModelStore = LocalModelStore(root)): String {
        assertTrue("$step: a model is installed", store.isInstalled("tiny"))
        val result = loaderOn(store).load("tiny")
        assertTrue("$step: expected a loaded model but got $result", result is ModelLoader.LoadResult.Ready)
        val digest = (result as ModelLoader.LoadResult.Ready).model.digest
        assertWhole(store, digest, step)
        return digest
    }

    /** The archive and the four files are those of the version with [digest], and the stamp says so. */
    internal fun assertWhole(store: LocalModelStore, digest: String, step: String) {
        val isNew = digest == newPin
        assertEquals("$step: the digest is one of the two versions", if (isNew) newPin else tinyPin, digest)
        assertArrayEquals("$step: the archive", if (isNew) newBytes else tinyBytes, store.archiveFile("tiny").readBytes())
        assertEquals("$step: the stamp", digest, store.installedDigest("tiny"))
        assertFilesHold(store, TarFixtures.TINY_FILES) {
            if (isNew) TarFixtures.contentOf("v2-$it", 64) else TarFixtures.contentOf(it, 48)
        }
    }

    /** The names in the staging folder of [root], sorted. */
    internal fun stagingOf(root: File): List<String> = LocalModelStore(root).stagingDirectory().list()?.sorted() ?: emptyList()

    /** Runs [action], which must end by [Killed]. */
    internal fun untilKilled(step: String, action: () -> Unit) {
        try {
            action()
        } catch (e: Killed) {
            return
        }
        throw AssertionError("$step: the process was to end here, and it did not")
    }
}
