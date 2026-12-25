package dev.breaker.dictation.ui

/**
 * The model download surface, as the app drives it.
 *
 * The app is the one that starts the download and hears from it as it runs, so it
 * needs a way to reach back into a view that draws the download: to say "draw it
 * again now" after a download makes progress or fails, and to say what the download
 * is doing. Both calls come from the main thread.
 *
 * The three download calls have empty defaults, so a view that draws no bar still
 * compiles and the calls do nothing to it. [showPhrases] and the three calls for the
 * download of the voice phrases have one too, for a view with no row for them.
 */
interface DownloadControl {
    /**
     * Re-reads the model providers and draws the screen again.
     *
     * The app calls this on resume and on every download callback, so a screen that
     * read "Not done yet" reads "Done" once the download finishes, without the view
     * being rebuilt.
     */
    fun refresh()

    /**
     * Puts focus on the model step's download button.
     *
     * Answers true when the button was there and was focused, and false when the
     * step has no button because the model is already ready.
     */
    fun focusDownload(): Boolean

    /**
     * Bytes are arriving: [doneMb] is the megabytes the app already shows, and [totalMb] is the total in
     * megabytes, or 0 when the total is not known.
     */
    fun downloadProgress(doneMb: Int, totalMb: Int) {}

    /** Every byte is in and the archive is being checked; the view draws the checking line. */
    fun downloadChecking() {}

    /** The download ended, either done or failed; the view reads the model and the line again. */
    fun downloadStopped() {}

    /**
     * Gives the view the app's reading of the voice phrases, the small model that hears the spoken phrases.
     *
     * The view asks [state] at every drawing and draws the answer, one of the PHRASES_ constants, as a row that
     * stands only while Voice control is on. [sizeMb] is the size of their download in megabytes. [onDownload] is
     * called when the row's button is pressed; the press is the yes to a download on mobile data. Until this is
     * called no row is drawn, and the call draws the screen again.
     */
    fun showPhrases(state: () -> Int, sizeMb: Int, onDownload: () -> Unit) {}

    /**
     * Bytes of the voice phrases are arriving: [doneMb] of [totalMb] megabytes, where a [totalMb] of 0 says that the
     * total is not known. The app calls it with 0 and 0 when their download begins. It never moves the speech model's bar.
     */
    fun phrasesProgress(doneMb: Int, totalMb: Int) {}

    /** Every byte of the voice phrases is in and their archive is being checked. */
    fun phrasesChecking() {}

    /** The download of the voice phrases ended, either done or failed. */
    fun phrasesStopped() {}

    /**
     * Says why the download of the voice phrases that the driver pressed for did not start: [sentence] stands under
     * their row until the next call, and null takes it away. A download that started by itself is never named here.
     */
    fun phrasesRefused(sentence: String?) {}

    /**
     * Gives the view the app's reading of where a speech model comes from. The view asks [line] with a model's id at
     * every drawing and draws the answer as it stands; null, the answer before a download of that model, draws nothing.
     */
    fun showModelSource(line: (id: String) -> String?) {}

    /**
     * Gives the view the app's reading of why a speech model was not downloaded: a refusal, or the ask on mobile data.
     * The view asks [sentence] with a model's id at every drawing and draws the answer, in Settings in that model's row
     * and in the first run above the buttons; null draws nothing. A press is the yes to an ask only while the answer
     * stands here, so a view that offers a download has to draw it.
     */
    fun showModelRefusal(sentence: (id: String) -> String?) {}

    companion object {
        /** The voice phrases can be heard: their model, or a trained one, is on the phone. */
        const val PHRASES_READY = 1

        /** The download of the voice phrases runs, or waits for another download to end. */
        const val PHRASES_DOWNLOADING = 2

        /** The voice phrases are missing and the phone is on a metered network, so the view asks. */
        const val PHRASES_ASK = 3

        /** The voice phrases are missing and the network is not metered: no download has run yet, or one failed. */
        const val PHRASES_MISSING = 4
    }
}
