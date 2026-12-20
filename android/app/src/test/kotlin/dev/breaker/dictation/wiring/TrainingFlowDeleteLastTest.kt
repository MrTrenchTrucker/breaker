package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.StoreResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Delete last after a kept take removes THAT take, by its id. The ids are scripted so that they are not in creation
 * order: the take kept last has the id that sorts first. With no take remembered (after a restart) the last of the
 * sorted list goes. A rejected take leaves the take kept before it remembered.
 */
class TrainingFlowDeleteLastTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(vararg ids: String): TrainingFlowRig = TrainingFlowRig(tmp.root, scriptedIds = ids.toList())

    private fun wakeIds(r: TrainingFlowRig): List<String> = checkNotNull(r.wiring.session()).store.list(PhraseKind.WAKE)

    /** One usable wake take: tap, one frame, check, settle. The take is kept under the next id the rig mints. */
    private fun keepTake(r: TrainingFlowRig) {
        r.flow.micTap()
        r.settle()
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.flow.micStop()
        r.settle()
        assertTrue("app: a usable take was not kept", r.record().kept)
    }

    @Test
    fun `delete last removes the take kept last even when its id sorts before an earlier one`() {
        val r = rig("z1", "a2")
        r.flow.open()
        r.settle()
        keepTake(r)
        keepTake(r)
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.settle()
        assertEquals("app: delete last removed the sorted last id, not the take kept last", listOf("z1"), wakeIds(r))
        assertEquals("app: delete last did not say deleted", TrainingControl.NOTE_DELETED, r.record().note)
    }

    @Test
    fun `after a restart nothing is remembered, so delete last removes the last of the sorted list`() {
        val r = rig("b1", "z2", "a3")
        r.flow.open()
        r.settle()
        r.seed(PhraseKind.WAKE, 2)
        keepTake(r)
        val second = r.restarted()
        second.open()
        r.settle()
        second.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.settle()
        assertEquals("app: after a restart delete last did not remove the sorted last id", listOf("a3", "b1"), wakeIds(r))
        assertEquals("app: after a restart delete last did not say deleted", TrainingControl.NOTE_DELETED, r.record().note)
    }

    @Test
    fun `a rejected take after a kept one leaves the kept take remembered, so delete last removes it`() {
        val r = rig("z1", "a2")
        r.flow.open()
        r.settle()
        r.seed(PhraseKind.WAKE, 1)
        keepTake(r)
        r.flow.micTap()
        r.settle()
        r.capture.frame(FloatArray(100) { 0.5f })
        r.flow.micStop()
        r.settle()
        assertEquals("app: the short take was not rejected", TrainingControl.NOTE_TOO_SHORT, r.record().note)
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.settle()
        assertEquals("app: delete last removed the sorted last id, not the take kept before the rejected one", listOf("z1"), wakeIds(r))
    }

    /** Wake 11 and send 10 stored, on the recording page: one delete last of the wake phrase tapped, its work not yet run. */
    private fun deleteInFlight(): TrainingFlowRig {
        val r = rig()
        r.seed(PhraseKind.WAKE, 11)
        r.seed(PhraseKind.SEND, 10)
        r.flow.open()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        assertEquals("app: the delete last is not queued on the take worker", 1, r.take.pending)
        return r
    }

    @Test
    fun `a second delete last tapped before the first answers removes nothing more and queues no work`() {
        val r = rig("z1", "a2")
        r.flow.open()
        r.settle()
        keepTake(r)
        keepTake(r)
        assertEquals("app: the two takes were not both stored", 2, wakeIds(r).size)
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        assertEquals("app: the second delete last queued work on the take worker", 1, r.take.pending)
        r.settle()
        assertEquals("app: two delete last taps removed more than the kept take", listOf("z1"), wakeIds(r))
    }

    @Test
    fun `start while a delete last is in flight is ignored and sends no upload`() {
        val r = deleteInFlight()
        r.flow.onAction(TrainingControl.ACTION_START)
        assertEquals("app: a start during a delete last queued a server call", 0, r.io.pending)
        r.settle()
        assertEquals("app: a start during a delete last sent an upload", 0, r.server.calls.count { it == "upload" })
    }

    @Test
    fun `next while a delete last is in flight changes no phrase`() {
        val r = deleteInFlight()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertEquals("app: next during a delete last moved to the send phrase", 1, r.record().phrase)
    }

    @Test
    fun `a mic tap while a delete last is in flight begins no take`() {
        val r = deleteInFlight()
        r.flow.micTap()
        assertEquals("app: a mic tap during a delete last queued a begin", 1, r.take.pending)
        r.settle()
        assertEquals("app: a mic tap during a delete last began the source", 0, r.capture.starts)
    }

    @Test
    fun `a take sent to the server is not on the phone, so delete last has nothing to offer for it`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 2)
        val store = checkNotNull(r.wiring.session()).store
        for (id in store.list(PhraseKind.WAKE)) {
            check(store.markConfirmed(PhraseKind.WAKE, id) is StoreResult.Ok<*>) { "app: a take could not be marked sent" }
            check(store.deleteOne(PhraseKind.WAKE, id) is StoreResult.Ok<*>) { "app: a sent take could not be removed from the phone" }
        }
        r.flow.open()
        r.settle()
        assertEquals("app: the sent takes are not counted as stored", 2, r.record().stored)
        assertEquals("app: a sent take is counted on the phone", 0, r.record().onPhone)
    }

    @Test
    fun `a take on the phone is counted on the phone, so delete last is offered for it`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 1)
        r.flow.open()
        r.settle()
        assertEquals("app: a take on the phone is not counted on the phone", 1, r.record().onPhone)
    }

    @Test
    fun `after a delete last settles the start, next and mic tap work again`() {
        val r = deleteInFlight()
        r.settle()
        assertEquals("app: the delete last did not remove one wake recording", 10, wakeIds(r).size)
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertEquals("app: next after the delete last did not move to the send phrase", 2, r.record().phrase)
        r.flow.onAction(TrainingControl.ACTION_START)
        r.settle()
        assertTrue("app: a start after the delete last did not reach the server", r.server.calls.contains("upload"))
        r.flow.micTap()
        r.settle()
        assertEquals("app: a mic tap after the delete last did not begin a take", 1, r.capture.starts)
    }
}
