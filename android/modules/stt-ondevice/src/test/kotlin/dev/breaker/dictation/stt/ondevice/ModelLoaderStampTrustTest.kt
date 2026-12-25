package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelFiles
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What a load believes about an installed model: the stamp first, then the registry pin, then the digest its archive
 * was installed with. Only a copy that is proven bad is deleted, and only that copy.
 */
class ModelLoaderStampTrustTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val id = StampFixture.MODEL
    private val calls = StampCalls()
    private val sink = ArrayList<String>()

    /** A loader whose registry pins [pin] with [size] bytes: by default another archive than the installed one. */
    private fun loader(
        store: LocalModelStore,
        pin: String = Fixtures.OTHER_PIN,
        size: Long = StampFixture.ENTRY.sizeBytes,
        verify: (File, String, Long) -> ModelIntegrity.Verdict = { file, wanted, bytes -> ModelIntegrity.verify(file, wanted, bytes) },
        digestOf: (File) -> String? = ModelIntegrity::sha256,
    ) = ModelLoader(
        store,
        StampFactory(calls),
        { if (it == id) StampFixture.ENTRY.copy(sha256 = pin, sizeBytes = size) else null },
        ModelDebugSink { sink.add(it) },
        verify = { file, wanted, bytes -> calls.verify++; verify(file, wanted, bytes) },
        digestOf = digestOf,
    )

    private fun installed(stamped: Boolean): LocalModelStore {
        val store = LocalModelStore(tmp.newFolder())
        seedStampArchive(store)
        seedStampUnpacked(store)
        if (stamped) writeStampFromFiles(store)
        return store
    }

    private fun marker(store: LocalModelStore) = File(store.directoryFor(id), LocalModelStore.VERIFIED_FILE)

    private fun assertAllThere(store: LocalModelStore, label: String) {
        assertTrue("$label: the archive stays", store.archiveFile(id).isFile)
        for (name in StampFixture.FILES) assertTrue("$label: $name stays", unpackedFileOf(store, name).isFile)
    }

    @Test
    fun `a stamped model loads whatever the registry pins and without reading its archive`() {
        val store = installed(stamped = true)
        val ready = stampReadyOf(loader(store, digestOf = { throw AssertionError("nothing is hashed: $it") }).load(id))
        assertEquals("the digest of the installed copy", StampFixture.DIGEST, ready.model.digest)
        assertEquals("no archive check", 0, calls.verify)
        assertAllThere(store, "stamped")
        assertEquals("the stamp is not rewritten", StampFixture.DIGEST, store.installedDigest(id))
    }

    @Test
    fun `a model without a stamp loads when its archive is the one that was installed`() {
        for ((label, size) in mapOf("another digest" to StampFixture.ENTRY.sizeBytes, "another size" to 99L)) {
            val store = installed(stamped = false)
            val ready = stampReadyOf(loader(store, size = size).load(id))
            assertEquals(label, StampFixture.DIGEST, ready.model.digest)
            assertEquals("$label: the stamp names the installed archive, not the pin", StampFixture.DIGEST, store.installedDigest(id))
            assertAllThere(store, label)
        }
        val store = installed(stamped = false)
        assertEquals("a pin that is no digest", StampFixture.DIGEST, stampReadyOf(loader(store, pin = "not a digest").load(id)).model.digest)
    }

    @Test
    fun `an archive that is neither the pinned nor the installed one is deleted with the reason of the pin`() {
        val markers = mapOf<String, (File) -> Boolean>(
            "another digest" to { it.writeText(Fixtures.VALID_PIN); true },
            "no marker" to { it.delete() },
        )
        for ((label, leave) in markers) {
            val store = installed(stamped = false)
            assertTrue(leave(marker(store)))
            sink.clear()
            val refused = stampRefusedOf(loader(store).load(id))
            assertEquals(label, ModelLoader.Refusal.VERIFICATION_REFUSED, refused.refusal)
            assertEquals(label, ModelMessages.CHECK_FAILED_DELETED, refused.detail)
            assertTrue("$label: ${sink.single()}", sink.single().startsWith("VERIFICATION_REFUSED: PIN_MISMATCH"))
            assertFalse(label, store.directoryFor(id).exists())
        }
    }

    @Test
    fun `a bad archive is deleted for a wrong size or a wrong digest and kept for every other answer`() {
        val provesBad = setOf(ModelIntegrity.Refusal.SIZE_MISMATCH, ModelIntegrity.Refusal.PIN_MISMATCH)
        for (reason in ModelIntegrity.Refusal.values()) {
            val store = installed(stamped = false)
            assertTrue(marker(store).delete())
            sink.clear()
            val refused = stampRefusedOf(loader(store, verify = { _, _, _ -> ModelIntegrity.Verdict.Refused(reason, "made up") }).load(id))
            if (reason in provesBad) {
                assertEquals(reason.name, ModelLoader.Refusal.VERIFICATION_REFUSED, refused.refusal)
                assertFalse("${reason.name}: deleted", store.directoryFor(id).exists())
            } else {
                assertEquals(reason.name, ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
                assertEquals(reason.name, ModelMessages.ENGINE_COULD_NOT_START, refused.detail)
                assertFalse("${reason.name}: nothing was to be deleted", refused.leftOnDisk)
                assertTrue(sink.single(), sink.single().contains("the archive could not be judged (${reason.name})"))
                assertAllThere(store, reason.name)
            }
        }
        assertEquals("no engine is asked for", 0, calls.create)
    }

    @Test
    fun `an archive that cannot be read for the second question is kept`() {
        val store = installed(stamped = false)
        val refused = stampRefusedOf(loader(store, digestOf = { null }).load(id))
        assertEquals(ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
        assertAllThere(store, "unreadable")
        stampReadyOf(loader(store).load(id))
    }

    @Test
    fun `an unpacked file that cannot be read is kept and one that changed is deleted`() {
        val name = StampFixture.FILES[1]
        val unread = installed(stamped = true)
        assertTrue(unpackedFileOf(unread, name).setLastModified(1_000_000L))
        val refused = stampRefusedOf(loader(unread, digestOf = { if (it.name == name) null else ModelIntegrity.sha256(it) }).load(id))
        assertEquals(ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
        assertFalse(refused.leftOnDisk)
        assertTrue(sink.single(), sink.single().contains("an unpacked file could not be read ($name)"))
        assertAllThere(unread, "unread")
        stampReadyOf(loader(unread).load(id))

        val changed = installed(stamped = true)
        unpackedFileOf(changed, name).writeText("Content of $name")
        assertTrue(unpackedFileOf(changed, name).setLastModified(1_000_000L))
        assertEquals(ModelLoader.Refusal.NOT_INSTALLED, stampRefusedOf(loader(changed).load(id)).refusal)
        assertFalse("a file with other bytes is deleted", unpackedFileOf(changed, name).exists())
        assertTrue("and only that file", changed.archiveFile(id).isFile)
        for (other in StampFixture.FILES - name) assertTrue("$other stays", unpackedFileOf(changed, other).isFile)
    }

    @Test
    fun `a model whose file names are not the registry's names is refused and kept`() {
        val renamed: (String) -> ModelEntry? = { checkNotNull(ModelRegistry.byId(id)).copy(files = ModelFiles("e.onnx", "d.onnx", "j.onnx", "t.txt")) }
        val installed = installed(stamped = true)
        val store = LocalModelStore(checkNotNull(installed.directoryFor(id).parentFile), lookup = renamed)
        val loader = ModelLoader(store, StampFactory(calls), { StampFixture.ENTRY.copy(sha256 = Fixtures.OTHER_PIN) }, profileLookup = renamed)
        assertEquals(ModelLoader.Refusal.NOT_INSTALLED, stampRefusedOf(loader.load(id)).refusal)
        assertAllThere(installed, "other names")
        assertEquals("the stamp stays as it is", StampFixture.DIGEST, installed.installedDigest(id))
    }

    @Test
    fun `the load's delete takes only the copy it judged`() {
        val store = installed(stamped = false)
        assertTrue(marker(store).delete())
        val staging = store.stagingDirectory()
        val download = Fixtures.writeText(File(staging, "$id.download"), "a download that is running")
        val next = Fixtures.writeText(File(staging, "$id.next/model.archive"), "a copy that is being built")
        val lastGood = Fixtures.writeBytes(File(staging, "$id.old/model.archive"), StampFixture.BYTES)
        assertEquals(ModelLoader.Refusal.VERIFICATION_REFUSED, stampRefusedOf(loader(store).load(id)).refusal)
        assertFalse(store.directoryFor(id).exists())
        for (kept in listOf(download, next, lastGood)) assertTrue("${kept.parentFile!!.name}/${kept.name} stays", kept.isFile)
        assertTrue("the last good copy comes back", store.isInstalled(id))
    }
}
