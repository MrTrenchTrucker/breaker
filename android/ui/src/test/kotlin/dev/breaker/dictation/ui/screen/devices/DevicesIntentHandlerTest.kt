package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.DeviceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DevicesIntentHandlerTest {

    /** A row for the device [id]; [thisPhone] marks the row of this phone. */
    private fun row(id: Long, name: String?, thisPhone: Boolean = false): DeviceItem =
        DeviceItem(id, name, "1 Dec 2026", thisPhone)

    /** A handler that records each callback: the ids signed out one at a time, and the calls to sign out the others. */
    private class Recorder {
        val signedOut = mutableListOf<Long>()
        var othersCalls = 0
        val handler = DevicesIntentHandler({ id -> signedOut.add(id) }, { othersCalls++ })
    }

    @Test
    fun `a new handler has no rows and is idle with no line`() {
        val handler = DevicesIntentHandler({ _ -> }, { })
        assertEquals(emptyList<DeviceItem>(), handler.items())
        assertEquals(DevicesState.Idle, handler.current())
        assertNull(handler.current().line())
    }

    @Test
    fun `setItems replaces the rows and keeps their order`() {
        val recorder = Recorder()
        val list = listOf(row(3L, "Tablet"), row(1L, null, thisPhone = true), row(2L, "Laptop"))
        recorder.handler.setItems(list)
        assertEquals(list, recorder.handler.items())
        recorder.handler.setItems(listOf(row(9L, "Other")))
        assertEquals(listOf(row(9L, "Other")), recorder.handler.items())
    }

    @Test
    fun `the current row has no sign out action and a tap on it calls nothing`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true), row(2L, "Tablet")))
        recorder.handler.tap(DevicesNodeIds.rowAction(1L))
        assertEquals(emptyList<Long>(), recorder.signedOut)
        assertEquals(0, recorder.othersCalls)
        assertEquals(DevicesState.Idle, recorder.handler.current())
    }

    @Test
    fun `a tap on another row sets busy and calls sign out once with its id`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true), row(2L, "Tablet")))
        recorder.handler.tap(DevicesNodeIds.rowAction(2L))
        assertEquals(listOf(2L), recorder.signedOut)
        assertEquals(0, recorder.othersCalls)
        assertEquals(DevicesState.Busy, recorder.handler.current())
        assertEquals(DevicesTexts.BUSY, recorder.handler.current().line())
    }

    @Test
    fun `the others button needs another row and a tap without one calls nothing`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true)))
        recorder.handler.tap(DevicesNodeIds.OTHERS)
        assertEquals(0, recorder.othersCalls)
        assertEquals(emptyList<Long>(), recorder.signedOut)
        assertEquals(DevicesState.Idle, recorder.handler.current())
    }

    @Test
    fun `the others button with another row sets busy and calls sign out others once`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true), row(2L, "Tablet"), row(3L, null)))
        recorder.handler.tap(DevicesNodeIds.OTHERS)
        assertEquals(1, recorder.othersCalls)
        assertEquals(emptyList<Long>(), recorder.signedOut)
        assertEquals(DevicesState.Busy, recorder.handler.current())
    }

    @Test
    fun `busy stops every tap and a second call`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true), row(2L, "Tablet"), row(3L, "Laptop")))
        recorder.handler.tap(DevicesNodeIds.rowAction(2L))
        recorder.handler.tap(DevicesNodeIds.rowAction(3L))
        recorder.handler.tap(DevicesNodeIds.OTHERS)
        assertEquals(listOf(2L), recorder.signedOut)
        assertEquals(0, recorder.othersCalls)
        assertEquals(DevicesState.Busy, recorder.handler.current())
    }

    @Test
    fun `a tap on an unknown id does nothing`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true), row(2L, "Tablet")))
        recorder.handler.tap(DevicesNodeIds.rowAction(99L))
        recorder.handler.tap("devices.signout.junk")
        recorder.handler.tap("something.else")
        assertEquals(emptyList<Long>(), recorder.signedOut)
        assertEquals(0, recorder.othersCalls)
        assertEquals(DevicesState.Idle, recorder.handler.current())
    }

    @Test
    fun `busy, doneOne, doneOthers and failed move the state and its line`() {
        val recorder = Recorder()
        recorder.handler.busy()
        assertEquals(DevicesState.Busy, recorder.handler.current())
        assertEquals(DevicesTexts.BUSY, recorder.handler.current().line())
        recorder.handler.doneOne()
        assertEquals(DevicesState.DoneOne, recorder.handler.current())
        assertEquals(DevicesTexts.DONE_ONE, recorder.handler.current().line())
        recorder.handler.doneOthers()
        assertEquals(DevicesState.DoneOthers, recorder.handler.current())
        assertEquals(DevicesTexts.DONE_OTHERS, recorder.handler.current().line())
        recorder.handler.failed("refused")
        assertEquals(DevicesState.Failed("refused"), recorder.handler.current())
        assertEquals("refused", recorder.handler.current().line())
        recorder.handler.failed(null)
        assertEquals(DevicesState.Idle, recorder.handler.current())
        assertNull(recorder.handler.current().line())
    }

    @Test
    fun `a failure shows its own line and never the one device done line`() {
        val recorder = Recorder()
        recorder.handler.failed("The device was not signed out.")
        assertEquals("The device was not signed out.", recorder.handler.current().line())
        assertFalse(recorder.handler.current().line() == DevicesTexts.DONE_ONE)
    }

    @Test
    fun `setItems ends busy and keeps a done line`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(2L, "Tablet")))
        recorder.handler.tap(DevicesNodeIds.rowAction(2L))
        assertEquals(DevicesState.Busy, recorder.handler.current())
        recorder.handler.setItems(listOf(row(3L, "Laptop")))
        assertEquals(DevicesState.Idle, recorder.handler.current())
        recorder.handler.doneOne()
        recorder.handler.setItems(listOf(row(3L, "Laptop")))
        assertEquals(DevicesState.DoneOne, recorder.handler.current())
        assertEquals(DevicesTexts.DONE_ONE, recorder.handler.current().line())
    }

    @Test
    fun `a done line stays until the next tap`() {
        val recorder = Recorder()
        recorder.handler.setItems(listOf(row(1L, "Phone", thisPhone = true), row(2L, "Tablet")))
        recorder.handler.doneOthers()
        recorder.handler.tap(DevicesNodeIds.rowAction(1L))
        assertEquals(DevicesState.DoneOthers, recorder.handler.current())
        recorder.handler.tap(DevicesNodeIds.rowAction(2L))
        assertEquals(DevicesState.Busy, recorder.handler.current())
    }
}
