package dev.breaker.dictation.stt.ondevice

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The two small records beside a model, the stamp and the verified marker, in every state a phone can leave them in.
 * After a power cut a small file is often there and empty or half written. The installed archive is another one than the
 * registry pins, so only a record can prove it. One proof is enough to load, and a model is only deleted when no record
 * was there at all. When the records are spent for good, the model is called missing and kept.
 */
class ModelLoaderRecordsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val id = StampFixture.MODEL
    private val hashed = ArrayList<String>()
    private val sink = ArrayList<String>()
    private var checks = 0

    /** How one record is left behind; [isRead] is false when its text cannot be had. */
    private class State(val name: String, val isRead: Boolean = true, val leave: (File) -> Unit)

    private val good = State("good") {}
    private val missing = State("missing") { assertTrue(it.delete()) }
    private val empty = State("empty") { it.writeText("") }
    private val blank = State("blank") { it.writeText(" \n") }
    private val damaged = State("damaged") { it.writeText(it.readText().take(40)) }
    private val folder = State("a folder in its place", isRead = false) { assertTrue(it.delete() && it.mkdir()) }

    /** A link to a file of Linux whose first read fails with an IOException. */
    private val unreadable = State("unreadable", isRead = false) {
        assertTrue(it.delete())
        Files.createSymbolicLink(it.toPath(), File(FAILING).toPath())
    }

    private fun installed(stamp: State, marker: State): LocalModelStore {
        val store = LocalModelStore(tmp.newFolder())
        seedStampArchive(store)
        seedStampUnpacked(store)
        writeStampFromFiles(store)
        stamp.leave(stampFileOf(store))
        marker.leave(markerOf(store))
        return store
    }

    private fun markerOf(store: LocalModelStore) = File(store.directoryFor(id), LocalModelStore.VERIFIED_FILE)

    /** A loader whose registry pins another digest and another size, or the installed archive when [pinned]. */
    private fun loader(store: LocalModelStore, pinned: Boolean = false): ModelLoader {
        val other = StampFixture.ENTRY.copy(sha256 = Fixtures.OTHER_PIN, sizeBytes = StampFixture.ENTRY.sizeBytes + 7)
        return ModelLoader(
            store,
            StampFactory(StampCalls()),
            { if (it == id) (if (pinned) StampFixture.ENTRY else other) else null },
            ModelDebugSink { sink.add(it) },
            verify = { file, pin, bytes -> checks++; ModelIntegrity.verify(file, pin, bytes) },
            digestOf = { hashed.add(it.name); ModelIntegrity.sha256(it) },
        )
    }

    private fun assertAllThere(store: LocalModelStore, label: String) {
        assertTrue("$label: the archive stays", store.archiveFile(id).isFile)
        for (name in StampFixture.FILES) assertTrue("$label: $name stays", unpackedFileOf(store, name).isFile)
    }

    private fun makeWhole(store: LocalModelStore) {
        for (record in listOf(stampFileOf(store), markerOf(store))) record.delete()
        store.markVerified(id, StampFixture.DIGEST)
        writeStampFromFiles(store)
    }

    private fun walk(states: List<State>) {
        for (stamp in states) for (marker in states) {
            val label = "stamp ${stamp.name}, marker ${marker.name}"
            val store = installed(stamp, marker)
            sink.clear()
            val result = loader(store).load(id)
            when {
                stamp === good || marker === good -> {
                    assertEquals("$label: one proof is enough", StampFixture.DIGEST, stampReadyOf(result).model.digest)
                    assertAllThere(store, label)
                }
                stamp === missing && marker === missing -> {
                    assertEquals(label, ModelLoader.Refusal.VERIFICATION_REFUSED, stampRefusedOf(result).refusal)
                    assertFalse("$label: nothing speaks for it", store.directoryFor(id).exists())
                }
                else -> {
                    val refused = stampRefusedOf(result)
                    val spent = stamp.isRead && marker.isRead
                    assertEquals(label, if (spent) ModelLoader.Refusal.NOT_INSTALLED else ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
                    assertEquals(label, if (spent) ModelMessages.MODEL_NOT_INSTALLED else ModelMessages.ENGINE_COULD_NOT_START, refused.detail)
                    assertFalse("$label: nothing was to be deleted", refused.leftOnDisk)
                    assertAllThere(store, label)
                    makeWhole(store)
                    assertEquals("$label: with whole records", StampFixture.DIGEST, stampReadyOf(loader(store).load(id)).model.digest)
                }
            }
        }
    }

    @Test
    fun `a record that is there but says nothing never costs the model`() = walk(listOf(good, missing, empty, blank, damaged, folder))

    @Test
    fun `a record that cannot be read never costs the model`() {
        assumeReadsFail()
        walk(listOf(good, missing, unreadable, damaged))
    }

    @Test
    fun `the archive the registry pins loads whatever the records say`() {
        val states = listOf(good, missing, empty, blank, damaged, folder)
        for (stamp in states) for (marker in states) {
            val label = "stamp ${stamp.name}, marker ${marker.name}"
            val store = installed(stamp, marker)
            assertEquals(label, StampFixture.DIGEST, stampReadyOf(loader(store, pinned = true).load(id)).model.digest)
        }
    }

    @Test
    fun `a stamp that says nothing is written new, so that only the first load hashes the archive`() {
        for (stamp in listOf(missing, empty, damaged)) {
            val store = installed(stamp, good)
            val loader = loader(store)
            hashed.clear()
            stampReadyOf(loader.load(id))
            assertEquals("${stamp.name}: the archive is hashed once", 1, hashed.count { it == LocalModelStore.ARCHIVE_NAME })
            assertEquals("${stamp.name}: the stamp is whole again", StampFixture.DIGEST, store.installedDigest(id))
            hashed.clear()
            checks = 0
            stampReadyOf(loader.load(id))
            assertEquals("${stamp.name}: the second load hashes nothing", emptyList<String>(), hashed)
            assertEquals("${stamp.name}: and checks no archive", 0, checks)
        }
    }

    @Test
    fun `a whole stamp with other file names still proves the archive`() {
        val store = installed(good, missing)
        val names = listOf("e.onnx", "d.onnx", "j.onnx", "t.txt")
        for (name in names) Fixtures.writeText(unpackedFileOf(store, name), "content of $name")
        val stamp = checkNotNull(UnpackedStamp.measure(store.extractedDirectory(id), names, StampFixture.DIGEST) { ModelIntegrity.sha256(it) })
        stampFileOf(store).writeText(stamp.encode())
        stampReadyOf(loader(store).load(id))
        assertAllThere(store, "other names")
    }

    private fun assumeReadsFail() {
        val fails = File(FAILING).exists() && try {
            File(FAILING).readText()
            false
        } catch (e: IOException) {
            true
        }
        assumeTrue("needs a Linux file whose first read fails", fails)
    }

    private companion object {
        const val FAILING = "/proc/self/mem"
    }
}
