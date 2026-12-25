package dev.breaker.dictation.ui.screen.about

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.dictation.ui.render.GrowingColumnView
import dev.breaker.dictation.ui.render.ScreenRenderer
import dev.breaker.dictation.ui.render.findTagged
import dev.breaker.dictation.ui.render.openForBleed
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme
import kotlin.concurrent.thread

/**
 * The view the app puts on the display for the About screen.
 *
 * A scroll view that answers [AboutControl]: it holds the last [AboutState] the app handed in and
 * the two callbacks [bind] stored, and every drawing renders the screen from the held state. A
 * redraw removes the child it drew before adding the new one, so the rows and the sentence follow
 * the app's facts. A tap on a row goes to the callback the app bound; before [bind] there is none,
 * so a tap does nothing. The back arrow asks the activity for its own back press.
 *
 * The server's facts come from the app through [showServer]. The licence files are the app's assets, and a file's
 * text is read when its row is tapped. A tap on a link opens the phone's browser; the sentence that no app could
 * open it goes away with the next tap. The view keeps its scroll place.
 *
 * Taps and drawings run on the main thread. Only a licence file, which can hold hundreds of kilobytes, is read on a
 * thread of its own, and its text is handed back to the main thread; a long one is drawn piece by piece. There is no lock.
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

    /** The callbacks of the two model update buttons, set by [bindModelUpdates] and absent before it. */
    private var onUpdateSpeech: () -> Unit = {}
    private var onUpdatePhrases: () -> Unit = {}

    /** The pieces of a long licence text after the first, kept over a new drawing so that a reader keeps the place. */
    private var pieces: GrowingColumnView? = null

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

    /** Stores the callbacks of the two model update buttons. A tap before this call does nothing. */
    override fun bindModelUpdates(onSpeech: () -> Unit, onPhrases: () -> Unit) {
        onUpdateSpeech = onSpeech
        onUpdatePhrases = onPhrases
    }

    /** Stores the model updates and draws the screen from them; facts equal to the held ones draw nothing. */
    override fun showModelUpdates(speechMb: Int?, speechLine: String?, phrasesMb: Int?, phrasesLine: String?, busy: Boolean) {
        val facts = AboutModelUpdates(speechMb?.let { AboutModelUpdate(it, speechLine) }, phrasesMb?.let { AboutModelUpdate(it, phrasesLine) }, busy)
        if (facts == screen.modelUpdates) return
        screen.modelUpdates = facts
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
        placePieces(rendered)
    }

    /** Puts the later pieces of a long licence text directly under its first piece in [page]. */
    private fun placePieces(page: View) {
        val labels = laterPieces(screen.licences)
        val first = findTagged(page, AboutNodeIds.LICENCE_TEXT)
        val column = first?.parent as? ViewGroup
        if (labels.isEmpty() || column == null) {
            pieces = null
            return
        }
        val held = pieces?.takeIf { it.labels == labels } ?: GrowingColumnView(context, labels) { renderer.render(it, theme) }
        (held.parent as? ViewGroup)?.removeView(held)
        column.addView(held, column.indexOfChild(first) + 1)
        pieces = held
    }

    /**
     * Back goes to the activity, which closes the screen the way its own Back does. A link and the list of
     * licences are handled here; a row tap goes to the callback the app bound for the action it reports.
     */
    private fun onIntent(intent: ScreenIntent) {
        if (intent == ScreenIntent.Back) {
            (context as? Activity)?.onBackPressed()
            return
        }
        if (intent !is ScreenIntent.About) return
        if (screen.linkFailed) {
            screen.linkFailed = false
            draw()
        }
        val link = AboutActions.linkIn(intent.action)
        if (link != null) {
            openLink(link)
            return
        }
        if (AboutActions.isLicence(intent.action)) {
            changeLicences(intent.action)
            return
        }
        if (screen.modelUpdates.offers(intent.action)) {
            if (intent.action == AboutActions.UPDATE_MODEL) onUpdateSpeech() else onUpdatePhrases()
            return
        }
        if (!AboutIntentHandler.accepts(intent.action, state)) return
        when (intent.action) {
            AboutActions.CHECK -> onCheck()
            AboutActions.INSTALL -> onInstall()
        }
    }

    /**
     * Works out the tap [action] on the list of licences away from the main thread, because it can read a file, and
     * draws the answer. An answer to a list that has changed since the tap is dropped.
     */
    private fun changeLicences(action: String) {
        val held = screen.licences
        thread {
            val changed = toggled(held, action, ::noticeText)
            post {
                if (changed != null && screen.licences === held) {
                    screen.licences = changed
                    draw()
                }
            }
        }
    }

    /** Hands [url] to the phone's browser. An address that is not one of the page's own links does nothing. */
    private fun openLink(url: String) {
        if (!AboutActions.isKnownLink(url)) return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            screen.linkFailed = true
            draw()
        } catch (e: SecurityException) {
            // The phone can refuse the page as well, and a tap may not close the app.
            screen.linkFailed = true
            draw()
        }
    }

    /** The text of the licence file [name], or null when it cannot be read. */
    private fun noticeText(name: String): String? =
        try {
            context.assets.open("$NOTICES_FOLDER/$name").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        }
}
