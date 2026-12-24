package dev.breaker.dictation.ui.screen.about

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.ScrollView
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.dictation.ui.render.ScreenRenderer
import dev.breaker.dictation.ui.render.openForBleed
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme

/**
 * The view the app puts on the display for the About screen.
 *
 * A scroll view that answers [AboutControl]: it holds the last [AboutState] the app handed in and
 * the two callbacks [bind] stored, and every drawing renders the screen from the held state. A
 * redraw removes the child it drew before adding the new one, so the rows and the sentence follow
 * the app's facts. A tap on a row goes to the callback the app bound; before [bind] there is none,
 * so a tap does nothing. The back arrow asks the activity for its own back press.
 *
 * The server's facts come from the app through [showServer]. The licence files are the app's assets: their
 * names are read once, and a file's text is read when its row is tapped. The view keeps its scroll place.
 *
 * Everything here runs on the main thread: taps and drawings. There is no thread, no posted work
 * and no lock.
 */
internal class AboutHostView(
    context: Context,
    private val screen: AboutScreen,
    private val theme: Theme,
    private val renderer: ScreenRenderer,
) : ScrollView(context), AboutControl {

    /** The state last drawn, carried into the next drawing so a redraw shows what the app last said. */
    private var state: AboutState = AboutState()

    /** The two callbacks a row tap calls, set by [bind] and absent before it. */
    private var onCheck: () -> Unit = {}
    private var onInstall: () -> Unit = {}

    init {
        screen.licences = AboutLicences(shippedNotices())
    }

    init {
        openForBleed()
        draw()
    }

    /** Stores the two callbacks a row tap calls. A tap before this call does nothing. */
    override fun bind(onCheck: () -> Unit, onInstall: () -> Unit) {
        this.onCheck = onCheck
        this.onInstall = onInstall
    }

    /** Stores the app's seven plain facts as the state, keeps the held refusal, and draws the screen from it. */
    override fun show(admin: Boolean, updateAvailable: Boolean, installReady: Boolean, checking: Boolean, installing: Boolean, failed: Boolean, upToDate: Boolean) {
        state = AboutState(admin, updateAvailable, installReady, checking, installing, failed, upToDate).copy(installRefused = state.installRefused)
        draw()
    }

    /** Stores whether the last install answer was a refusal. It draws nothing: the next drawing shows it. */
    override fun setInstallRefused(refused: Boolean) {
        state = state.copy(installRefused = refused)
    }

    /** Stores what the app knows about the server and draws the screen from it; facts equal to the held ones draw nothing. */
    override fun showServer(address: String?, connected: Boolean?, version: String?) {
        val facts = AboutServer(address, connected, version)
        if (facts == screen.server) return
        screen.server = facts
        draw()
    }

    /** Redraws the screen from the last facts the app handed in. */
    override fun refresh() {
        draw()
    }

    /** Removes the child drawn before, then renders the held state and adds the new child. */
    private fun draw() {
        removeAllViews()
        val rendered = renderer.render(screen.render(state), theme, ::onIntent)
        addView(rendered, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
    }

    /**
     * Back goes to the activity, which closes the screen the way its own Back does. A row tap goes to
     * the callback the app bound for the action it reports.
     */
    private fun onIntent(intent: ScreenIntent) {
        if (intent == ScreenIntent.Back) {
            (context as? Activity)?.onBackPressed()
            return
        }
        if (intent !is ScreenIntent.About) return
        val changed = screen.licences?.let { toggled(it, intent.action, ::noticeText) }
        if (changed != null) {
            screen.licences = changed
            draw()
            return
        }
        if (!AboutIntentHandler.accepts(intent.action, state)) return
        when (intent.action) {
            AboutActions.CHECK -> onCheck()
            AboutActions.INSTALL -> onInstall()
        }
    }

    /** The licence files of the app, read once. A function of its own, so no class made in the constructor names the platform. */
    private fun shippedNotices(): List<String> = noticeNames(::assetNames)

    /** The names in the asset folder [folder]; none for a file or a folder that cannot be listed. */
    private fun assetNames(folder: String): List<String> =
        try {
            context.assets.list(folder)?.toList().orEmpty()
        } catch (e: Exception) {
            emptyList()
        }

    /** The text of the licence file [name], or null when it cannot be read. */
    private fun noticeText(name: String): String? =
        try {
            context.assets.open("$NOTICES_FOLDER/$name").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        }
}
