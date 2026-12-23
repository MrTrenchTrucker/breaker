package dev.breaker.dictation.ui.screen.training

/**
 * One approved word: the id it has in the approved words file, the [TrainingTexts] constant that
 * carries it, and the approved text copied character for character from that file.
 */
internal data class ApprovedWord(val id: String, val constant: String, val text: String)

/**
 * The approved words of the training screens. Each entry is copied from the approved words file;
 * a word the file shows with a placeholder or a count is tested through the function that fills it.
 */
internal object TrainingApprovedWords {

    val ALL: List<ApprovedWord> = listOf(
        ApprovedWord("U1", "TITLE", "Train your voice"),
        ApprovedWord("U1", "SETTINGS_HELP", "Record \"Breaker Breaker\" and \"And I'm Gone\" in your own voice so Breaker hears you better."),
        ApprovedWord("U3", "TITLE", "Train your voice"),
        ApprovedWord("U4a", "PHRASE_1", "Breaker Breaker"),
        ApprovedWord("U4a", "SAY_THIS_PHRASE", "Say this phrase"),
        ApprovedWord("U4b", "PHRASE_2", "And I'm Gone"),
        ApprovedWord("U4b", "SAY_THIS_PHRASE", "Say this phrase"),
        ApprovedWord("U4c", "PHRASE_1_OF_2", "Phrase 1 of 2"),
        ApprovedWord("U4c", "PHRASE_2_OF_2", "Phrase 2 of 2"),
        ApprovedWord("U5", "SURROUNDINGS", "Record where you will really use Breaker: in the truck, with the engine on, or wherever you dictate."),
        ApprovedWord("U7a", "RECORD", "Record"),
        ApprovedWord("U7b", "STOP", "Stop"),
        ApprovedWord("U7c", "TRY_AGAIN", "Try again"),
        ApprovedWord("U7d", "KEEP", "Keep"),
        ApprovedWord("U7e", "CANCEL", "Cancel"),
        ApprovedWord("U7f", "NEXT_PHRASE", "Next phrase"),
        ApprovedWord("U7f", "DONE_RECORDING", "Done recording"),
        ApprovedWord("U8a", "TOO_SHORT", "That was too short. Say the whole phrase."),
        ApprovedWord("U8b", "TOO_LONG", "That was too long. Say only the phrase."),
        ApprovedWord("U8c", "SILENT", "Breaker could not hear you. Speak a little louder."),
        ApprovedWord("U8d", "MIC_NOT_STARTED", "The microphone did not start. Try again."),
        ApprovedWord("U8e", "MIC_TAKEN", "Another app still has the microphone. Try again when it is free."),
        ApprovedWord("U8f", "MIC_PERMISSION", "Breaker cannot listen because microphone access is off. Turn it on in Settings, Apps, Breaker, Permissions."),
        ApprovedWord("U9a", "DELETE_LAST", "Delete last"),
        ApprovedWord("U9b", "DELETE", "Delete"),
        ApprovedWord("U9b", "CANCEL", "Cancel"),
        ApprovedWord("U9c", "DELETED", "Deleted."),
        ApprovedWord("U9c", "DELETE_FAILED", "Could not delete it."),
        ApprovedWord("U9e", "SENT_TO_SERVER", "Sent to the server"),
        ApprovedWord("U10", "STAY_NOTE", "Your recordings stay on this phone until you train or delete them."),
        ApprovedWord("U12a", "START", "Train my voice"),
        ApprovedWord("U12b", "START_NOTE", "Pressing this sends your recordings to your server. Nothing is sent before."),
        ApprovedWord("U13a", "UPLOADING", "Sending your recordings..."),
        ApprovedWord("U13b", "QUEUED", "Waiting for the server to start."),
        ApprovedWord("U13c", "RUNNING", "Training. This can take a few minutes. You can leave and come back here to finish."),
        ApprovedWord("U14a", "DONE", "Training is done."),
        ApprovedWord("U14b", "INSTALLING", "Getting your trained phrases..."),
        ApprovedWord("U15a", "NOT_SIGNED_IN", "Sign in to your server to train your voice."),
        ApprovedWord("U15b", "NO_SERVER", "Add a server address in Settings to train your voice."),
        ApprovedWord("U15c", "TRY_LATER", "Could not reach the server. Try again later. Your recordings are safe."),
        ApprovedWord("U15d", "TRAINING_FAILED", "Training did not work this time. Try again."),
        ApprovedWord("U15e", "NEEDS_MORE", "The server needs more recordings. Record a few more of each phrase and try again."),
        ApprovedWord("U15f", "MODEL_REFUSED", "Your trained phrases did not pass the check, so they were not used. Breaker keeps using the standard phrases. Try training again."),
        ApprovedWord("U15g", "NOT_SAVED", "Breaker could not save this on your phone. Free some space and try again."),
        ApprovedWord("U15h", "NOT_SAVED", "Breaker could not save this on your phone. Free some space and try again."),
        ApprovedWord("U15i", "DELETE_PENDING", "Your recordings are removed from this phone. The server has not confirmed the delete yet. Breaker tries again the next time you press Train my voice or delete."),
        ApprovedWord("U15j", "UPLOAD_REFUSED", "The server did not accept your recordings, so nothing was trained. Breaker keeps using the standard phrases. Record the phrases again and try once more."),
        ApprovedWord("U16a", "INSTALLED", "Training is done. Your phrases are in use."),
        ApprovedWord("U16b", "NOT_TURNED_ON", "Your trained phrases could not be turned on. Breaker keeps using the standard phrases."),
        ApprovedWord("U17", "USING_TRAINED", "Using: your trained phrases"),
        ApprovedWord("U17", "USING_STANDARD", "Using: the standard phrases"),
        ApprovedWord("U18a", "STANDARD_CONTROL", "Use the standard phrases"),
        ApprovedWord("U18b", "STANDARD_ASK", "Go back to the standard phrases?"),
        ApprovedWord("U18b", "STANDARD_NOTE", "Your trained phrases are removed from this phone. Your recordings stay."),
        ApprovedWord("U18b", "USE_STANDARD", "Use standard"),
        ApprovedWord("U18b", "CANCEL", "Cancel"),
        ApprovedWord("U19a", "EVERYTHING_CONTROL", "Delete everything"),
        ApprovedWord("U19b", "EVERYTHING_ASK", "Delete everything?"),
        ApprovedWord("U19b", "EVERYTHING_NOTE", "Your recordings and your trained phrases are removed from this phone and from the server. Breaker goes back to the standard phrases."),
        ApprovedWord("U19b", "DELETE", "Delete"),
        ApprovedWord("U19b", "CANCEL", "Cancel"),
        ApprovedWord("U19c", "DELETE_PENDING", "Your recordings are removed from this phone. The server has not confirmed the delete yet. Breaker tries again the next time you press Train my voice or delete."),
        ApprovedWord("U20", "PRIVACY", "Your recordings are kept only on this phone and your own server account. The phone deletes each one after the server has it, and you can delete everything at any time."),
        ApprovedWord("U21", "MIC_LABEL", "Record the phrase"),
        ApprovedWord("U21", "MIC_STOP_LABEL", "Stop recording"),
        ApprovedWord("U21", "TRY_AGAIN_LABEL", "Record this phrase again"),
        ApprovedWord("U21", "KEEP_LABEL", "Keep this recording"),
        ApprovedWord("U21", "DELETE_LAST_LABEL", "Delete the last recording"),
        ApprovedWord("U22", "RECORDING_LINE", "Recording. Android shows its microphone dot."),
        ApprovedWord("M1", "NOTHING_YET", "Nothing recorded yet."),
        ApprovedWord("M2", "MIC_TAKEN_MID_TAKE", "Another app took the microphone, so this recording was dropped. Try again when it is free."),
        ApprovedWord("M3", "CHECKING_EARLIER", "Training was started earlier. Checking on it..."),
        ApprovedWord("M4", "MIC_FAILED", "Recording stopped because the microphone failed."),
        ApprovedWord("M5", "VOICE_OFF", "Voice control is off. Your trained phrases work only when it is on."),
        ApprovedWord("M6", "RECORD_HEADING", "Record"),
        ApprovedWord("M6", "TRAIN_HEADING", "Train"),
        ApprovedWord("M7", "AGAIN_CONTROL", "Train again"),
        ApprovedWord("M7", "AGAIN_ASK", "Train again?"),
        ApprovedWord("M7", "AGAIN_NOTE", "This deletes your trained phrases and recordings, then you record them again. The standard phrases are used until your new training is done."),
        ApprovedWord("M8", "DELETING", "Deleting your training..."),
        ApprovedWord("M9", "TO_STANDARD", "Going back to the standard phrases..."),
        ApprovedWord("P1", "PLAIN_HTTP_START", "Your server address is plain http. You can record and train, but Breaker will not download the result. Use an https address to get it."),
        ApprovedWord("P2", "PLAIN_HTTP_REFUSED", "Training is done, but your server uses plain http, so Breaker will not download the result. Switch to an https address and try again."),
        ApprovedWord("L1", "LOCKED_HINT", "Sign in and set a server address first"),
    )

    /** The approved text of [constant] under the word id [id]; fails unless exactly one entry has both. */
    fun word(id: String, constant: String): String {
        val found = ALL.filter { it.id == id && it.constant == constant }
        check(found.size == 1) { "expected one entry for $id and $constant, found ${found.size}" }
        return found.single().text
    }
}
