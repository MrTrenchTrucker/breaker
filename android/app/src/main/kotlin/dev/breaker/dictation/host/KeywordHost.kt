package dev.breaker.dictation.host

import android.content.Context
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.dictation.wiring.Background
import dev.breaker.dictation.wiring.DownloadOutcome
import dev.breaker.dictation.wiring.KeywordAutoDownload
import dev.breaker.dictation.wiring.MainPost
import dev.breaker.dictation.wiring.appMeteredNow
import dev.breaker.dictation.wiring.keywordDownloaderFor
import dev.breaker.dictation.wiring.keywordModelInstalled
import dev.breaker.dictation.wiring.thenOnDone
import dev.breaker.dictation.wiring.whenVoiceControlOn

/**
 * The keyword model's own download for the tile host (issue #16), kept out of the tile host's file.
 *
 * Its downloader runs on [modelBackground], the speech model's serial background, so a keyword install and a
 * speech install never run at the same time, and it reads the same [store]. The automatic download asks nothing,
 * says nothing and starts nothing on mobile data (a reading that throws counts as metered), and it runs only while
 * Voice control is on ([voiceControl] is read at each start; a reading that throws counts as off). [maybeStart] is
 * called on the main thread when the service goes on, and [afterSpeech] wraps a speech download's answer so a `Done`
 * starts it too. [onDone] is called after a keyword download that ends `Done`.
 */
internal class KeywordHost(
    context: Context,
    store: LocalModelStore,
    modelBackground: Background,
    main: MainPost,
    private val voiceControl: () -> Boolean,
) {

    /** Called on the main thread when the keyword download ends `Done`; the tile host sets it to start idle wake listening. */
    var onDone: () -> Unit = {}

    private val downloader = keywordDownloaderFor(store, modelBackground, main, appMeteredNow(context))

    private val auto = KeywordAutoDownload(
        installed = { keywordModelInstalled(store) },
        metered = appMeteredNow(context),
        request = { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, thenOnDone(onFinished) { onDone() }) },
    )

    /** Downloads the keyword model when it is missing, the network is not metered and Voice control is on. Main thread. */
    fun maybeStart() {
        whenVoiceControlOn(voiceControl) { auto.maybeStart() }
    }

    /** [onFinished] for a speech download, followed by [maybeStart] when the download ends `Done`. */
    fun afterSpeech(onFinished: (DownloadOutcome) -> Unit): (DownloadOutcome) -> Unit = thenOnDone(onFinished) { maybeStart() }
}
