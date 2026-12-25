package dev.breaker.dictation.host

import android.content.Context
import android.view.View
import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.dictation.stt.ondevice.UserKeywordLoad
import dev.breaker.dictation.stt.ondevice.UserKeywordLoader
import dev.breaker.dictation.wiring.Background
import dev.breaker.dictation.wiring.DownloadOutcome
import dev.breaker.dictation.wiring.KeywordAutoDownload
import dev.breaker.dictation.wiring.KeywordBar
import dev.breaker.dictation.wiring.MainPost
import dev.breaker.dictation.wiring.ModelSources
import dev.breaker.dictation.wiring.VoicePhrases
import dev.breaker.dictation.wiring.appMeteredNow
import dev.breaker.dictation.wiring.keywordDownloaderFor
import dev.breaker.dictation.wiring.keywordModelInstalled
import dev.breaker.dictation.wiring.thenOnDone
import dev.breaker.dictation.wiring.userKeywordStore
import dev.breaker.dictation.wiring.whenVoiceControlOn

/**
 * The keyword model's own download for the tile host (issue #16), kept out of the tile host's file.
 *
 * Its downloader runs on [modelBackground], the speech model's serial background, so a keyword install and a
 * speech install never run at the same time, and it reads the same [store]. The automatic download asks nothing,
 * says nothing and starts nothing on mobile data (a reading that throws counts as metered), and it runs only while
 * Voice control is on ([voiceControl] is read at each start; a reading that throws counts as off). [maybeStart] is
 * called on the main thread when the service goes on and when the app is opened, and [afterSpeech] wraps a speech
 * download's answer so a `Done` starts it too. [onDone] is called after a keyword download that ends `Done`.
 * [phrases] is what the Settings screen shows of it, with the press that downloads on mobile data too; the screen is
 * drawn again, in a post of its own, each time a keyword download begins or ends. [phrases] is also the bar of the
 * downloader, handed over as a late reference because it is made from the downloader. The model comes from the server at
 * [serverUrl], read once for each download, or from GitHub.
 */
internal class KeywordHost(
    private val context: Context,
    store: LocalModelStore,
    modelBackground: Background,
    main: MainPost,
    serverUrl: () -> String,
    private val voiceControl: () -> Boolean,
) {

    /** Called on the main thread when the keyword download ends `Done`; the tile host sets it to start idle wake listening. */
    var onDone: () -> Unit = {}

    private val sources = ModelSources(serverUrl)

    private val downloader = keywordDownloaderFor(store, sources, modelBackground, main, KeywordBar.late { phrases }, appMeteredNow(context)) { main.post { phrases.redraw() } }

    private val auto = KeywordAutoDownload(
        installed = { keywordModelInstalled(store) },
        metered = appMeteredNow(context),
        request = { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, thenOnDone(onFinished) { onDone() }) },
    )

    /** The voice phrases for the Settings row and for the opening of the app. */
    val phrases: VoicePhrases = VoicePhrases(
        downloader = downloader,
        installed = { keywordModelInstalled(store) },
        trained = { UserKeywordLoader(userKeywordStore(context.filesDir)).load() is UserKeywordLoad.Ready },
        metered = appMeteredNow(context),
        quietStart = { maybeStart() },
        onDone = { onDone() },
    )

    /** Downloads the keyword model when it is missing, the network is not metered and Voice control is on. Main thread. */
    fun maybeStart() {
        whenVoiceControlOn(voiceControl) { auto.maybeStart() }
    }

    /** [onFinished] for a speech download, followed by [maybeStart] when the download ends `Done`. */
    fun afterSpeech(onFinished: (DownloadOutcome) -> Unit): (DownloadOutcome) -> Unit = thenOnDone(onFinished) { maybeStart() }
}

/** Gives the settings view [view] the row of the voice phrases: their state now and the press that downloads them. */
internal fun showPhrasesOn(app: BreakerApp, view: View) = app.tileHost.phrases.showOn(view)
