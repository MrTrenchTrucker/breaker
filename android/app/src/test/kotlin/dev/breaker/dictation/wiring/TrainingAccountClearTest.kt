package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The training data goes through the same clear path as the rest of the previous account's data: the account-change
 * guard at sign-in and the start-up finish of an interrupted sign-in. Real owner and marker files in a temporary folder,
 * recorded fakes for the stores. Not tried on a phone.
 */
class TrainingAccountClearTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val steps: MutableList<String> = ArrayList()
    private var ownerWhenTrainingCleared: OwnerState? = null
    private var trainingError: RuntimeException? = null

    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }
    private val markers by lazy { ClearMarkers(tmp.root) }

    private fun guard(): LocalAccountChangeGuard = LocalAccountChangeGuard(
        ownerFile = ownerFile,
        markerFile = markers.signInMarkerFile,
        clearQueue = { steps.add("queue") },
        clearCursor = { steps.add("cursor") },
        clearRows = { steps.add("rows") },
        clearTombstones = { steps.add("tombstones") },
        clearTraining = {
            ownerWhenTrainingCleared = ownerFile.read()
            steps.add("training")
            trainingError?.let { throw it }
        },
    )

    private fun finishes(identity: PreviousIdentity): Boolean = finishStartUpClears(
        markers = markers,
        filesDir = tmp.root,
        previousIdentity = { identity },
        clearQueue = { steps.add("queue") },
        clearCursor = { steps.add("cursor") },
        clearRows = { steps.add("rows") },
        clearTombstones = { steps.add("tombstones") },
        clearTraining = { steps.add("training") },
        clearInstalledModel = { steps.add("model") },
    )

    @Test
    fun `a different account clears the training data after the history and before the new owner is recorded`() {
        ownerFile.write(1L)
        guard().beforeStore(2L, PreviousIdentity.Known(1L))
        assertEquals("app: the training data was not cleared in the guard's order", listOf("queue", "cursor", "rows", "tombstones", "training"), steps)
        assertEquals("app: the new owner was recorded before the training clear", OwnerState.Known(1L), ownerWhenTrainingCleared)
        assertEquals("app: the new owner was not recorded", OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `an unknown identity clears the training data`() {
        guard().beforeStore(2L, PreviousIdentity.Unknown)
        assertTrue("app: an unknown identity kept the training data", steps.contains("training"))
    }

    @Test
    fun `the same account signing in again keeps the training data`() {
        ownerFile.write(2L)
        guard().beforeStore(2L, PreviousIdentity.Known(2L))
        assertEquals("app: the same account lost its training data", emptyList<String>(), steps)
    }

    @Test
    fun `a training clear that fails refuses the sign in and leaves the marker set and the owner unchanged`() {
        ownerFile.write(1L)
        trainingError = IllegalStateException("fails")
        try {
            guard().beforeStore(2L, PreviousIdentity.Known(1L))
            fail("app: a failed training clear did not refuse the sign-in")
        } catch (expected: IllegalStateException) {
            assertTrue("app: the marker was cleared after a failed training clear", markers.signInClearMarkerIsSet())
            assertEquals("app: the owner changed after a failed training clear", OwnerState.Known(1L), ownerFile.read())
        }
    }

    @Test
    fun `an interrupted sign in finishes the training clear at start up`() {
        markers.setSignInClearMarker()
        assertTrue("app: the finish did not run", finishes(PreviousIdentity.Known(2L)))
        assertEquals("app: the start-up finish order changed", listOf("queue", "cursor", "rows", "tombstones", "training"), steps)
        assertFalse("app: the marker was left set", markers.signInClearMarkerIsSet())
    }

    @Test
    fun `a start up with no marker clears no training data`() {
        assertFalse(finishes(PreviousIdentity.Known(2L)))
        assertEquals("app: the training data was cleared with no marker", emptyList<String>(), steps)
    }

    @Test
    fun `the real clear removes every account folder and the installed model through the guard`() {
        val training = File(tmp.root, TRAINING_FOLDER)
        File(training, "1/wake").mkdirs()
        File(training, "1/wake/a.wav").writeText("x")
        File(training, "2").mkdirs()
        File(training, "stray").writeText("x")
        val installed = userKeywordStore(tmp.root).directory()
        installed.mkdirs()
        File(installed, "model").writeText("x")
        val real = LocalAccountChangeGuard(
            ownerFile = ownerFile,
            markerFile = markers.signInMarkerFile,
            clearQueue = {},
            clearCursor = {},
            clearRows = {},
            clearTombstones = {},
            clearTraining = { clearTrainingData(tmp.root) },
        )
        ownerFile.write(1L)
        real.beforeStore(2L, PreviousIdentity.Known(1L))
        assertFalse("app: a training folder survived the account change", training.exists())
        assertFalse("app: the installed model survived the account change", installed.exists())
    }

    @Test
    fun `clearing with nothing there succeeds`() {
        clearTrainingData(tmp.root)
        assertFalse(File(tmp.root, TRAINING_FOLDER).exists())
    }

    @Test
    fun `both parts run and a model that cannot be removed throws`() {
        File(File(tmp.root, TRAINING_FOLDER), "1").mkdirs()
        try {
            clearTrainingData(tmp.root, removeModel = { false })
            fail("app: a model that was not removed did not throw")
        } catch (expected: IllegalStateException) {
            assertFalse("app: the folder was kept because the model failed", File(tmp.root, TRAINING_FOLDER).exists())
        }
    }

    @Test
    fun `the model is still removed when the training folder cannot be cleared and the clear throws`() {
        var modelCalls = 0
        try {
            clearTrainingData(tmp.root, removeFolder = { false }, removeModel = { modelCalls += 1; true })
            fail("app: a folder that was not cleared did not throw")
        } catch (expected: IllegalStateException) {
            assertEquals("app: the model part did not run when the folder part failed", 1, modelCalls)
        }
    }

    @Test
    fun `a link in the training folder is deleted and its target is kept`() {
        val outside = tmp.newFolder("outside")
        File(outside, "keep.txt").writeText("keep")
        val training = File(tmp.root, TRAINING_FOLDER)
        training.mkdirs()
        try {
            Files.createSymbolicLink(File(training, "link").toPath(), outside.toPath())
        } catch (e: java.io.IOException) {
            assumeNoException(e)
        } catch (e: UnsupportedOperationException) {
            assumeNoException(e)
        }
        clearTrainingData(tmp.root, removeModel = { true })
        assertFalse("app: the training folder was kept", training.exists())
        assertEquals("app: the target of a link was deleted", "keep", File(outside, "keep.txt").readText())
    }

    @Test
    fun `a sign-in that fails after the clear restores the owner and the cleared training data stays gone`() {
        ownerFile.write(1L)
        val seeded = File(tmp.root, "$TRAINING_FOLDER/1/wake/a.wav")
        seeded.parentFile.mkdirs()
        seeded.writeText("x")
        val g = LocalAccountChangeGuard(
            ownerFile = ownerFile,
            markerFile = markers.signInMarkerFile,
            clearQueue = { steps.add("queue") },
            clearCursor = { steps.add("cursor") },
            clearRows = { steps.add("rows") },
            clearTombstones = { steps.add("tombstones") },
            clearTraining = { clearTrainingData(tmp.root) },
        )
        g.beforeStore(2L, PreviousIdentity.Known(1L))
        val stepsBefore = steps.toList()
        g.abandon()
        assertEquals("app: abandon did not restore the previous owner", OwnerState.Known(1L), ownerFile.read())
        assertFalse("app: abandon left the sign-in marker set", markers.signInClearMarkerIsSet())
        assertFalse("app: the cleared training data came back or was not cleared", seeded.exists())
        assertEquals("app: abandon ran a clear a second time", stepsBefore, steps)
    }
}
