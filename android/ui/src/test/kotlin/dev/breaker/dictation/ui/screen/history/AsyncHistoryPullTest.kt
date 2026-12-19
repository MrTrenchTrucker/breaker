package dev.breaker.dictation.ui.screen.history

import org.junit.Assert.assertEquals
import org.junit.Test

/** A change the sync pull makes to the store is drawn on the main side while the view is attached, and only then. */
class AsyncHistoryPullTest {

    /** A rig whose view is attached and has read its first page. */
    private fun attachedRig(): Rig {
        val rig = Rig(listOf(transcription("keep-1"), transcription("drop-1")))
        rig.view.reopen()
        rig.prime()
        return rig
    }

    /** The pull removes one row from the store and tells the listeners. */
    private fun pullRemovesDrop(rig: Rig) {
        rig.store.rows.removeAll { it.id == "drop-1" }
        rig.store.pulledChange()
    }

    @Test
    fun `a pulled change while the view is attached is handed to the main side`() {
        val rig = attachedRig()

        pullRemovesDrop(rig)

        assertEquals(1, rig.main.size)
    }

    @Test
    fun `a pulled change is read and drawn only after the main side runs`() {
        val rig = attachedRig()
        val readsBefore = rig.store.listCalls.size
        pullRemovesDrop(rig)

        rig.queue.runAll()
        assertEquals("a read ran on the calling thread", readsBefore, rig.store.listCalls.size)

        rig.main.runAll()
        rig.queue.runAll()
        rig.main.runAll()
        assertEquals(listOf("history.row.keep-1"), rig.drawn.last().rowIds())
    }

    @Test
    fun `a pulled change after the view detaches is not handed to the main side`() {
        val rig = attachedRig()
        rig.view.close()

        pullRemovesDrop(rig)

        assertEquals(0, rig.main.size)
    }
}
