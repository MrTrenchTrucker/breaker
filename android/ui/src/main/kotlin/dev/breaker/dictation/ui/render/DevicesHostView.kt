package dev.breaker.dictation.ui.render

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.breaker.dictation.ui.DeviceItem
import dev.breaker.dictation.ui.DevicesControl
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.devices.DevicesIntentHandler
import dev.breaker.dictation.ui.screen.devices.DevicesNodeIds
import dev.breaker.dictation.ui.screen.devices.DevicesTexts
import dev.breaker.dictation.ui.screen.devices.createdLineOf
import dev.breaker.dictation.ui.screen.devices.devicesHead
import dev.breaker.dictation.ui.screen.devices.signOutButton
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/*
 * The view the app puts on the display for the Devices screen.
 *
 * It begins with the shared title bar, whose back arrow asks the activity for its own back press.
 * It lists the devices the account is signed in on: per row the name when there is one, the last seen
 * line, the created line when there is one, and on the row of this phone the words This phone; on every
 * other row the Sign out button. Under the list come the button that signs out every other device (only
 * when another row exists), the empty line (only when no other row exists), the hint, and the state line.
 * Every redraw rebuilds the kit segment from the handler's rows and state and keeps the scroll position.
 *
 * Everything here runs where the app delivers taps, attachment and its answers, all in one place.
 */

internal class DevicesHostView(
    context: Context,
    private val theme: Theme,
    private val handler: DevicesIntentHandler,
) : ScrollView(context), DevicesControl {

    private val holder = FrameLayout(context)
    private val renderer = ScreenRenderer(context)

    init {
        addView(holder, FrameLayout.LayoutParams(MATCH, WRAP))
        openForBleed()
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
        show()
    }

    /** Rebuilds the screen from the handler's rows and state and keeps the scroll position. */
    private fun show() {
        val held = scrollY
        holder.removeAllViews()
        holder.addView(
            renderer.render(Screen(DevicesNodeIds.SCREEN, DevicesTexts.TITLE, screenNodes()), theme, ::onIntent),
            FrameLayout.LayoutParams(MATCH, WRAP),
        )
        scrollTo(0, held)
    }

    /** The kit nodes of the whole screen, top to bottom. */
    private fun screenNodes(): List<Node> {
        val items = handler.items()
        return buildList<Node> {
            addAll(devicesHead())
            items.forEach {
                add(rowBox(it))
                add(Spacer("devices.row.${it.id}.end", Space.L))
            }
            if (items.any { !it.thisPhone }) {
                add(signOutButton(DevicesNodeIds.OTHERS, DevicesTexts.SIGN_OUT_OTHERS))
                add(Spacer(DevicesNodeIds.GAP_HINT, Space.L))
            } else {
                add(Label("devices.empty", DevicesTexts.EMPTY, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
            }
            add(Label("devices.hint", DevicesTexts.HINT, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
            handler.current().line()?.let { add(Label("devices.line", it, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
        }
    }

    /**
     * One device's kit node: the name when there is one, the last seen line, the created line when there is one,
     * then the phone's mark or the Sign out button.
     */
    private fun rowBox(item: DeviceItem): Box {
        val row = "devices.row.${item.id}"
        return Box(
            id = row,
            background = PaletteSlot.BACKGROUND,
            children = buildList<Node> {
                item.name?.let { add(Label("$row.name", it, TypeRole.BODY, PaletteSlot.TEXT)) }
                add(Label("$row.seen", DevicesTexts.LAST_SEEN_PREFIX + item.lastSeenText, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
                createdLineOf(item)?.let { add(Label("$row.created", it, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
                if (item.thisPhone) {
                    add(Label("$row.this", DevicesTexts.THIS_PHONE, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
                } else {
                    add(Spacer("$row.gap", Space.S))
                    add(signOutButton(DevicesNodeIds.rowAction(item.id), DevicesTexts.SIGN_OUT))
                }
            },
        )
    }

    /**
     * Back goes to the activity, which closes the screen the way its own Back does, also while a sign-out
     * is in flight. A tap on a Sign out or the sign-out-all button goes to the handler; any other tap only
     * redraws.
     */
    private fun onIntent(intent: ScreenIntent) {
        if (intent == ScreenIntent.Back) {
            (context as? Activity)?.onBackPressed()
            return
        }
        if (intent is ScreenIntent.Setup) handler.tap(intent.action)
        show()
    }

    override fun refresh() {
        show()
    }

    override fun showDevices(items: List<DeviceItem>) {
        handler.setItems(items)
        show()
    }

    override fun busy() {
        handler.busy()
        show()
    }

    override fun doneOne() {
        handler.doneOne()
        show()
    }

    override fun doneOthers() {
        handler.doneOthers()
        show()
    }

    override fun failed(line: String?) {
        handler.failed(line)
        show()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        show()
    }
}

/** The layout size that fills the width. */
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** The layout size that wraps the content. */
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
