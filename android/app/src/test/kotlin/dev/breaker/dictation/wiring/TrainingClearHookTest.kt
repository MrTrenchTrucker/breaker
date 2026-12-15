package dev.breaker.dictation.wiring

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The one callback that clearTrainingData runs first (TrainingClearHook). The hook is process-wide state: it is an object
 * that every caller of the clear shares, and a callback set by one test would still be held when the next test clears
 * the training data. So every test resets the hook before it runs (@Before) and again after it ends (@After), and no test
 * relies on what an earlier test left. The clear itself is driven with recorded folder and model removals in a
 * temporary folder, so no real model is touched.
 */
class TrainingClearHookTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val events: MutableList<String> = ArrayList()
    private val removedFolders: MutableList<File> = ArrayList()

    @Before
    fun resetBefore() {
        TrainingClearHook.reset()
    }

    @After
    fun resetAfter() {
        TrainingClearHook.reset()
    }

    /** Runs the clear with recorded removals: the folder and the model answer true, and each records its name. */
    private fun clear() {
        clearTrainingData(
            tmp.root,
            removeFolder = { folder ->
                removedFolders.add(folder)
                events.add("folder")
                true
            },
            removeModel = {
                events.add("model")
                true
            },
        )
    }

    @Test
    fun `a held callback runs before the training folder and the installed model are removed`() {
        TrainingClearHook.set { events.add("callback") }
        clear()
        assertEquals("app: the clear order changed", listOf("callback", "folder", "model"), events)
        assertEquals("app: the folder removed is not the training folder", File(tmp.root, TRAINING_FOLDER), removedFolders.single())
    }

    @Test
    fun `with no callback held the clear still removes the folder and the model`() {
        TrainingClearHook.reset()
        clear()
        assertEquals("app: the clear with no callback did not remove both", listOf("folder", "model"), events)
    }

    @Test
    fun `setting a callback twice runs only the second one`() {
        TrainingClearHook.set { events.add("first") }
        TrainingClearHook.set { events.add("second") }
        clear()
        assertEquals("app: the first callback still ran after it was replaced", listOf("second", "folder", "model"), events)
    }

    @Test
    fun `fire with nothing set does nothing and does not throw`() {
        TrainingClearHook.reset()
        TrainingClearHook.fire()
        assertEquals("app: fire with nothing held recorded something", emptyList<String>(), events)
    }

    @Test
    fun `fire keeps the callback held, so a second fire runs it again`() {
        var runs = 0
        TrainingClearHook.set { runs += 1 }
        TrainingClearHook.fire()
        TrainingClearHook.fire()
        assertEquals("app: the held callback was dropped by its own fire", 2, runs)
    }

    @Test
    fun `reset removes the callback so a later fire runs nothing`() {
        var runs = 0
        TrainingClearHook.set { runs += 1 }
        TrainingClearHook.reset()
        TrainingClearHook.fire()
        assertEquals("app: a callback survived the reset", 0, runs)
    }

    @Test
    fun `a callback left by an earlier set is gone after a reset and the clear runs without it`() {
        TrainingClearHook.set { events.add("left over") }
        TrainingClearHook.reset()
        clear()
        assertTrue("app: a callback left by an earlier set ran after the reset", events.none { it == "left over" })
        assertEquals("app: the clear after the reset did not run both removals", listOf("folder", "model"), events)
    }

    @Test
    fun `setting null clears the hold the same way a reset does`() {
        TrainingClearHook.set { events.add("held") }
        TrainingClearHook.set(null)
        clear()
        assertEquals("app: setting null did not clear the hold", listOf("folder", "model"), events)
    }

    @Test
    fun `a hook that throws does not skip the folder and the model removals`() {
        TrainingClearHook.set {
            events.add("hook attempted")
            throw IllegalStateException("hook failed")
        }
        clear()
        assertEquals("app: a throwing hook skipped a removal", listOf("hook attempted", "folder", "model"), events)
    }

    @Test
    fun `a hook that throws leaves the result to the two removals`() {
        TrainingClearHook.set {
            events.add("hook attempted")
            throw IllegalStateException("hook failed")
        }
        try {
            clearTrainingData(
                tmp.root,
                removeFolder = { events.add("folder"); false },
                removeModel = { events.add("model"); true },
            )
            fail("app: the clear returned although the folder removal failed")
        } catch (expected: IllegalStateException) {
            // the check after both removals refuses the clear: the throwing hook did not change that result
        }
        assertEquals("app: a throwing hook changed the removals", listOf("hook attempted", "folder", "model"), events)
    }

    @Test
    fun `a hook that does not throw behaves as before`() {
        TrainingClearHook.set { events.add("callback") }
        clear()
        assertEquals("app: a hook that does not throw changed the clear", listOf("callback", "folder", "model"), events)
    }
}
