package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.DeviceItem

/*
 * The Devices screen's memory, and the one place its taps are turned into state.
 *
 * It holds the rows last set and the state last drawn. A tap on the Sign out button of another device
 * moves the state to busy and calls the sign-out callback once with that device's id. The button that
 * signs out every other device does the same, and only when another row exists. A tap on the row of
 * this phone, a tap on an id that is not in the rows, and any tap while busy change nothing.
 * Call it from one caller at a time: it holds no monitor.
 */

internal class DevicesIntentHandler(
    private val onSignOut: (Long) -> Unit,
    private val onSignOutOthers: () -> Unit,
) {

    private var rows: List<DeviceItem> = emptyList()
    private var state: DevicesState = DevicesState.Idle

    /** The rows as they were last set, in the order they were set. */
    fun items(): List<DeviceItem> = rows

    /** Replaces the rows. A busy state ends here; a done or failed line stays until the next tap. */
    fun setItems(list: List<DeviceItem>) {
        rows = list.toList()
        if (state is DevicesState.Busy) state = DevicesState.Idle
    }

    /** The state as it stands now. */
    fun current(): DevicesState = state

    /** Handles a tap on the control named [action]. */
    fun tap(action: String) {
        if (state is DevicesState.Busy) return
        if (action == DevicesNodeIds.OTHERS) {
            if (rows.none { !it.thisPhone }) return
            state = DevicesState.Busy
            onSignOutOthers()
            return
        }
        val id = DevicesNodeIds.idOf(action) ?: return
        val row = rows.firstOrNull { it.id == id } ?: return
        if (row.thisPhone) return
        state = DevicesState.Busy
        onSignOut(id)
    }

    /** Moves the state to busy: a sign-out is in flight. */
    fun busy() {
        state = DevicesState.Busy
    }

    /** Moves the state to the line for one device signed out. */
    fun doneOne() {
        state = DevicesState.DoneOne
    }

    /** Moves the state to the line for every other device signed out. */
    fun doneOthers() {
        state = DevicesState.DoneOthers
    }

    /** Moves the state to failed with [line], or back to idle when [line] is null. */
    fun failed(line: String?) {
        state = if (line == null) DevicesState.Idle else DevicesState.Failed(line)
    }
}
