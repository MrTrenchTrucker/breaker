package dev.breaker.dictation.stt.ondevice

/**
 * Receives the technical text of a model problem: file paths, exception class
 * and message, digests. That text must never reach a user.
 *
 * It never receives transcript text or audio. The app wires it to the platform
 * log later; this module has no Android log dependency, so the sink is the seam.
 */
fun interface ModelDebugSink {
    /** Records [message] for a developer. [message] is not shown to a user. */
    fun debug(message: String)
}

/** The default sink: drops every message. */
object NoDebugSink : ModelDebugSink {
    override fun debug(message: String) {}
}

/**
 * The sentences a user may see about a model. Each names the class of problem
 * in plain words; none carries a path, an exception text or a digest.
 */
object ModelMessages {
    /** The requested model id is not in the registry. */
    const val MODEL_UNKNOWN = "That model is not available."

    /** The registry entry belongs to a model family this engine cannot run. */
    const val MODEL_WRONG_FAMILY = "The on-device engine cannot run that model."

    /** No archive is stored for the model. */
    const val MODEL_NOT_INSTALLED = "The model is not installed. Download it first."

    /** The archive failed its check and was removed. */
    const val CHECK_FAILED_DELETED = "The model file failed its check and was deleted. Download it again."

    /** The archive failed its check and could not be removed, so it is still on the phone. */
    const val CHECK_FAILED_NOT_DELETED = "The model file failed its check but could not be deleted."

    /** The archive passed its check but the engine could not start with it. */
    const val ENGINE_COULD_NOT_START = "The on-device engine could not start with this model."

    /** The verified archive could not be written to the phone's storage. */
    const val SAVE_FAILED = "The model could not be saved on the phone."

    /** The model archive could not be fetched. */
    const val MODEL_DOWNLOAD_FAILED = "The model could not be downloaded."

    /** The downloaded archive failed its check and was thrown away. */
    const val DOWNLOAD_FAILED_CHECK = "The downloaded file failed its check and was discarded. Try again."

    /** The downloaded archive failed its check and could not be removed, so it is still on the phone. */
    const val DOWNLOAD_FAILED_CHECK_NOT_DELETED = "The downloaded file failed its check but could not be discarded."

    /** The downloaded archive held something unsafe or was damaged, so it was not unpacked. */
    const val UNPACK_REFUSED = "The model file could not be unpacked safely. Download it again."

    /** The phone could not do the unpacking (a write or the final move failed). */
    const val UNPACK_FAILED = "The model could not be unpacked on the phone."

    /** There was not enough free space for the unpacked files. */
    const val UNPACK_NO_SPACE = "There is not enough free space to unpack the model."

    /** There was not enough free space on the phone to download the model. */
    const val DOWNLOAD_NO_SPACE = "There is not enough free space on the phone to download the model."

    /** Appended after another sentence when removing the bad file also failed. */
    const val COULD_NOT_DELETE = " The file could not be deleted."

    /** The model comes, or came, from the user's own server. */
    const val FROM_SERVER = "From your server"

    /** The model comes, or came, from GitHub. */
    const val FROM_GITHUB = "From GitHub (k2-fsa/sherpa-onnx)"

    /** A server address is set, but the server did not answer or has no copy, so GitHub was used. */
    const val FELL_BACK_TO_GITHUB = "Your server could not give this model, so it came from GitHub (k2-fsa/sherpa-onnx)."

    /** The sentence for a model whose source is [source]; [fellBack] as [SourceResult.Resolved] says it. */
    fun sourceLine(source: PinSource, fellBack: Boolean): String = when (source) {
        PinSource.SERVER -> FROM_SERVER
        PinSource.GITHUB -> if (fellBack) FELL_BACK_TO_GITHUB else FROM_GITHUB
    }

    /**
     * The sentence for a source that cannot give the model now. [waitMinutes] is told only for the two busy
     * reasons; a busy source that names no wait means one minute.
     */
    fun sourceRefused(reason: SourceReason, waitMinutes: Int?): String = when (reason) {
        SourceReason.NOT_HOSTED -> "This model cannot be downloaded."
        SourceReason.SERVER_FETCHING -> "Your server is still getting this model. Try again in a few minutes."
        SourceReason.SERVER_BUSY -> "Your server is busy. Try again in ${minutes(waitMinutes)}."
        SourceReason.SERVER_BAD_ANSWER ->
            "Your Breaker server gave an answer the app cannot use, so the model was not downloaded."
        SourceReason.GITHUB_UNREACHABLE ->
            "GitHub cannot be reached right now, so the model cannot be downloaded. Try again later."
        SourceReason.GITHUB_BUSY -> "GitHub is busy. Try again in ${minutes(waitMinutes)}."
        SourceReason.GITHUB_NOT_FOUND -> "GitHub does not have this model file right now, so it cannot be downloaded."
        SourceReason.GITHUB_NO_CHECKSUM -> "GitHub gives no checksum for this file, so Breaker won't install it."
        SourceReason.GITHUB_TOO_LARGE -> "The file on GitHub is much bigger than expected, so Breaker won't install it."
        SourceReason.GITHUB_BAD_ANSWER -> "GitHub gave an answer the app cannot use, so the model was not downloaded."
    }

    private fun minutes(wait: Int?): String = if (wait == null || wait <= 1) "1 minute" else "$wait minutes"
}
