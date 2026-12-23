package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl

/*
 * Every word the training screens show. Each constant is a sentence or label as
 * the approved words are written. The counts (10, 15, 20) are never written here:
 * they arrive as parameters of the functions below.
 */
internal object TrainingTexts {
    // Titles, headings and the Settings row
    const val TITLE = "Train your voice"
    const val RECORD_HEADING = "Record"
    const val TRAIN_HEADING = "Train"
    const val SETTINGS_HELP = "Record \"Breaker Breaker\" and \"And I'm Gone\" in your own voice so Breaker hears you better."
    const val USING_TRAINED = "Using: your trained phrases"
    const val USING_STANDARD = "Using: the standard phrases"
    const val VOICE_OFF = "Voice control is off. Your trained phrases work only when it is on."
    const val LOCKED_HINT = "Sign in and set a server address first"

    // Recording screen: the phrase, the surroundings, the mic words and the notes
    const val SAY_THIS_PHRASE = "Say this phrase"
    const val PHRASE_1 = "Breaker Breaker"
    const val PHRASE_2 = "And I'm Gone"
    const val PHRASE_1_OF_2 = "Phrase 1 of 2"
    const val PHRASE_2_OF_2 = "Phrase 2 of 2"
    const val SURROUNDINGS = "Record where you will really use Breaker: in the truck, with the engine on, or wherever you dictate."
    const val RECORD = "Record"
    const val STOP = "Stop"
    const val RECORDING_LINE = "Recording. Android shows its microphone dot."
    const val TRY_AGAIN = "Try again"
    const val KEEP = "Keep"
    const val CANCEL = "Cancel"
    const val NEXT_PHRASE = "Next phrase"
    const val DONE_RECORDING = "Done recording"
    const val TOO_SHORT = "That was too short. Say the whole phrase."
    const val TOO_LONG = "That was too long. Say only the phrase."
    const val SILENT = "Breaker could not hear you. Speak a little louder."
    const val MIC_NOT_STARTED = "The microphone did not start. Try again."
    const val MIC_TAKEN = "Another app still has the microphone. Try again when it is free."
    const val MIC_PERMISSION = "Breaker cannot listen because microphone access is off. Turn it on in Settings, Apps, Breaker, Permissions."
    const val MIC_TAKEN_MID_TAKE = "Another app took the microphone, so this recording was dropped. Try again when it is free."
    const val MIC_FAILED = "Recording stopped because the microphone failed."
    const val NOT_SAVED = "Breaker could not save this on your phone. Free some space and try again."
    const val NOTHING_YET = "Nothing recorded yet."
    const val STAY_NOTE = "Your recordings stay on this phone until you train or delete them."

    // Recording screen: delete controls and their notices
    const val DELETE_LAST = "Delete last"
    const val DELETE = "Delete"
    const val DELETED = "Deleted."
    const val DELETE_FAILED = "Could not delete it."
    const val SENT_TO_SERVER = "Sent to the server"

    // Accessibility words
    const val MIC_LABEL = "Record the phrase"
    const val MIC_STOP_LABEL = "Stop recording"
    const val TRY_AGAIN_LABEL = "Record this phrase again"
    const val KEEP_LABEL = "Keep this recording"
    const val DELETE_LAST_LABEL = "Delete the last recording"

    // Training screen: the start, the progress and the results
    const val START = "Train my voice"
    const val START_NOTE = "Pressing this sends your recordings to your server. Nothing is sent before."
    const val UPLOADING = "Sending your recordings..."
    const val QUEUED = "Waiting for the server to start."
    const val RUNNING = "Training. This can take a few minutes. You can leave and come back here to finish."
    const val DONE = "Training is done."
    const val INSTALLING = "Getting your trained phrases..."
    const val INSTALLED = "Training is done. Your phrases are in use."
    const val DELETING = "Deleting your training..."
    const val TO_STANDARD = "Going back to the standard phrases..."
    const val CHECKING_EARLIER = "Training was started earlier. Checking on it..."
    const val NOT_SIGNED_IN = "Sign in to your server to train your voice."
    const val NO_SERVER = "Add a server address in Settings to train your voice."
    const val TRY_LATER = "Could not reach the server. Try again later. Your recordings are safe."
    const val TRAINING_FAILED = "Training did not work this time. Try again."
    const val NEEDS_MORE = "The server needs more recordings. Record a few more of each phrase and try again."
    const val MODEL_REFUSED = "Your trained phrases did not pass the check, so they were not used. Breaker keeps using the standard phrases. Try training again."
    const val PLAIN_HTTP_START = "Your server address is plain http. You can record and train, but Breaker will not download the result. Use an https address to get it."
    const val PLAIN_HTTP_REFUSED = "Training is done, but your server uses plain http, so Breaker will not download the result. Switch to an https address and try again."
    const val DELETE_PENDING = "Your recordings are removed from this phone. The server has not confirmed the delete yet. Breaker tries again the next time you press Train my voice or delete."
    const val NOT_TURNED_ON = "Your trained phrases could not be turned on. Breaker keeps using the standard phrases."
    const val UPLOAD_REFUSED = "The server did not accept your recordings, so nothing was trained. Breaker keeps using the standard phrases. Record the phrases again and try once more."
    const val PRIVACY = "Your recordings are kept only on this phone and your own server account. The phone deletes each one after the server has it, and you can delete everything at any time."

    // Training screen: back to the standard phrases, and delete everything
    const val STANDARD_CONTROL = "Use the standard phrases"
    const val STANDARD_ASK = "Go back to the standard phrases?"
    const val STANDARD_NOTE = "Your trained phrases are removed from this phone. Your recordings stay."
    const val USE_STANDARD = "Use standard"
    const val EVERYTHING_CONTROL = "Delete everything"
    const val EVERYTHING_ASK = "Delete everything?"
    const val EVERYTHING_NOTE = "Your recordings and your trained phrases are removed from this phone and from the server. Breaker goes back to the standard phrases."

    // Training screen: train again, which removes the trained phrases and recordings, then records them again
    const val AGAIN_CONTROL = "Train again"
    const val AGAIN_ASK = "Train again?"
    const val AGAIN_NOTE = "This deletes your trained phrases and recordings, then you record them again. The standard phrases are used until your new training is done."

    /** The count line of one phrase: [stored] recordings against the usual count, and the most allowed. */
    fun progressLine(stored: Int, usual: Int, most: Int): String = when {
        stored >= most -> "$stored recorded. That is the most."
        stored >= usual -> "$stored recorded. Add more if you like, up to $most."
        else -> "$stored of $usual recorded"
    }

    /** The screen-reader words for the count line of one phrase: [stored] against the usual count, and the most allowed. */
    fun progressDescription(stored: Int, usual: Int, most: Int): String = when {
        stored >= most -> "$stored recordings made for this phrase. That is the most."
        stored >= usual -> "$stored recordings made for this phrase. You can add more, up to $most."
        else -> "$stored of $usual recordings made for this phrase"
    }

    /** The line under the count while [stored] is below [minimum], or null when it is not. */
    fun extraLine(stored: Int, minimum: Int): String? =
        if (stored < minimum) "At least $minimum are needed." else null

    /** The take limit in plain words, from the shortest and the longest take in seconds; null when the app gives no limit. */
    fun limitLine(minSeconds: Float, maxSeconds: Float): String? =
        if (maxSeconds > TrainingControl.NO_LIMIT_SECONDS) "Say it in ${seconds(minSeconds)} to ${seconds(maxSeconds)} seconds" else null

    /** A length in seconds, without a decimal part when it is whole: the shortest take reads as "0.5", the longest as "3". */
    private fun seconds(value: Float): String =
        if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()

    /** The line that says why training is not offered yet. */
    fun notEnoughLine(minimum: Int, wake: Int, send: Int): String =
        "Not enough yet. Record at least $minimum of each phrase. $PHRASE_1: $wake so far. $PHRASE_2: $send so far."

    /** The "Phrase n of 2" line for [phrase]. */
    fun phraseOf(phrase: Int): String = if (phrase > 1) PHRASE_2_OF_2 else PHRASE_1_OF_2

    /** The phrase to say for [phrase]. */
    fun phraseWord(phrase: Int): String = if (phrase > 1) PHRASE_2 else PHRASE_1

    /** The line that says which model is in use. */
    fun usingLine(trained: Boolean): String = if (trained) USING_TRAINED else USING_STANDARD
}
