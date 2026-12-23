package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.DeviceRow
import dev.breaker.dictation.ui.DeviceItem
import dev.breaker.dictation.ui.DevicesControl

/** The device list call: the rows of the devices on the session, or null when nothing was sent. */
internal fun interface DevicesSource {
    fun devices(): List<DeviceRow>?
}

/**
 * The two sign-out calls over the service. [signOutDevice] answers true when the device is signed out now, false when
 * it was already gone, and null when nothing was sent. [signOutOthers] answers how many devices were signed out, or
 * null when nothing was sent.
 */
internal class DevicesActions(
    val signOutDevice: (Long) -> Boolean?,
    val signOutOthers: () -> Int?,
)

/**
 * The rows as the list shows them. Each row keeps its id and its name, the last-seen time and the created time, when
 * the row has one, are given to [dateText] for the phone's own date text, and the current row is the phone's own row.
 * The order of the rows is kept.
 */
internal fun itemsOf(rows: List<DeviceRow>, dateText: (Long) -> String): List<DeviceItem> =
    rows.map { row -> DeviceItem(row.id, row.name, dateText(row.lastSeenMs), row.current, row.createdAtMs?.let { millis -> dateText(millis) }) }

/**
 * What one devices call settled to. [Failed] is a call that was sent and failed, with the module's own sentence to
 * show, or null for no line. [NothingSent] is a null answer: nothing was sent, so it shows failed with no line.
 */
internal sealed interface DevicesOutcome {
    data class Listed(val items: List<DeviceItem>) : DevicesOutcome
    data object DoneOne : DevicesOutcome
    data object DoneOthers : DevicesOutcome
    data class Failed(val line: String?) : DevicesOutcome
    data object NothingSent : DevicesOutcome
}

/**
 * The devices screen's handler. Each call runs on the background and its answer is posted to the control on the main
 * side. A sign-out that worked, or found the device already gone, posts its done line and then lists the devices
 * again. A sign-out that failed posts its own sentence and then lists the devices again, so the person sees what is
 * still signed in; the failure line stays on the screen across that list. A sign-out that sent nothing posts failed
 * with no line and lists nothing again. The list is read on the same background run, so no second submit is made from
 * inside a submit. A failure never escapes the background block, and this file writes no sentence.
 */
internal class DevicesHandler(
    private val source: DevicesSource,
    private val actions: DevicesActions,
    private val dateText: (Long) -> String,
    private val main: MainPost,
    private val background: Background,
) {
    /** The control the answers go to; null while no view is open. */
    var control: DevicesControl? = null

    /** Lists the devices on the background, then shows the answer on the main side. */
    fun load() {
        background.submit {
            val listed = listing()
            main.post { answer(listed) }
        }
    }

    /** Signs one device out by its id, posts the answer, and lists the devices again unless nothing was sent. */
    fun signOut(id: Long) {
        background.submit {
            val outcome = settle {
                val gone: Boolean? = actions.signOutDevice(id)
                if (gone == null) DevicesOutcome.NothingSent else DevicesOutcome.DoneOne
            }
            finishSignOut(outcome)
        }
    }

    /** Signs every other device out, posts the answer, and lists the devices again unless nothing was sent. */
    fun signOutOthers() {
        background.submit {
            val outcome = settle {
                val count: Int? = actions.signOutOthers()
                if (count == null) DevicesOutcome.NothingSent else DevicesOutcome.DoneOthers
            }
            finishSignOut(outcome)
        }
    }

    /** Posts a sign-out's answer, then lists again on the same background run unless nothing was sent. */
    private fun finishSignOut(outcome: DevicesOutcome) {
        main.post { answer(outcome) }
        if (outcome == DevicesOutcome.NothingSent) return
        val listed = listing()
        main.post { answer(listed) }
    }

    private fun listing(): DevicesOutcome = settle {
        val rows: List<DeviceRow>? = source.devices()
        if (rows == null) DevicesOutcome.NothingSent else DevicesOutcome.Listed(itemsOf(rows, dateText))
    }

    private fun settle(block: () -> DevicesOutcome): DevicesOutcome =
        try {
            block()
        } catch (failure: AuthFailure) {
            DevicesOutcome.Failed(failure.message)
        } catch (failure: Exception) {
            DevicesOutcome.Failed(null)
        }

    private fun answer(outcome: DevicesOutcome) {
        val view = control ?: return
        when (outcome) {
            is DevicesOutcome.Listed -> view.showDevices(outcome.items)
            DevicesOutcome.DoneOne -> view.doneOne()
            DevicesOutcome.DoneOthers -> view.doneOthers()
            is DevicesOutcome.Failed -> view.failed(outcome.line)
            DevicesOutcome.NothingSent -> view.failed(null)
        }
    }
}
