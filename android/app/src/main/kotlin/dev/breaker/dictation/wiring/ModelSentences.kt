package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.PinSource
import kotlin.math.roundToInt

/** The plain sentences about the speech model. */
object ModelSentences {
    /** Shown when dictation starts and the speech model is not on the phone. */
    const val NO_MODEL: String = "Download the speech model in Breaker first."

    /** Shown when dictation starts in Server mode and no server address is set. */
    const val NO_SERVER_ADDRESS: String = "Set your server address in Breaker first."

    /** Added to a failed take's line in Auto mode when there is no phone model to take over. */
    const val NO_PHONE_MODEL_HINT: String = "There is no phone model to take over."

    /** A failed Auto take whose server was out of reach, with no phone model. */
    const val SERVER_AND_PHONE_OUT: String = "The server is out of reach and there is no phone model."

    /** Shown while the speech model is being downloaded from the user's own server. */
    private const val DOWNLOADING_FROM_SERVER_TEMPLATE: String = "Downloading the speech model from your Breaker server ({size} MB)..."

    /** Shown while the speech model is being downloaded from GitHub. */
    private const val DOWNLOADING_FROM_GITHUB_TEMPLATE: String = "Downloading the speech model from GitHub (k2-fsa/sherpa-onnx) ({size} MB)..."

    /** The downloading sentence for [mb] megabytes that come from [source]. */
    fun downloadingFrom(source: PinSource, mb: Int): String =
        when (source) {
            PinSource.SERVER -> DOWNLOADING_FROM_SERVER_TEMPLATE
            PinSource.GITHUB -> DOWNLOADING_FROM_GITHUB_TEMPLATE
        }.replace("{size}", mb.toString())

    /** The downloading sentence for a registry model of [sizeMb] mebibytes from GitHub, with the size Android shows. */
    fun downloadingFor(sizeMb: Int): String = downloadingFrom(PinSource.GITHUB, mibToMb(sizeMb))

    /** The size in decimal megabytes Android shows, from the registry's mebibytes. */
    fun mibToMb(sizeMb: Int): Int = (sizeMb * 1.048576).roundToInt()

    /** Asked on a metered network (mobile data) before a download starts; the placeholder is megabytes. */
    private const val METERED_TEMPLATE: String = "You are on mobile data. Tap Download again to use {size} MB."

    /** The mobile-data ask for a model of [sizeMb] mebibytes, with the size Android shows. */
    fun meteredFor(sizeMb: Int): String = meteredForMb(mibToMb(sizeMb))

    /** The mobile-data ask for a download of [mb] megabytes. */
    fun meteredForMb(mb: Int): String = METERED_TEMPLATE.replace("{size}", mb.toString())

    /** Asked under a model row of the About screen on mobile data; the placeholder is megabytes. */
    private const val METERED_UPDATE_TEMPLATE: String = "You are on mobile data. Tap Update model again to use {size} MB."

    /** The mobile-data ask of the About screen for an update of [mb] megabytes. */
    fun meteredUpdateFor(mb: Int): String = METERED_UPDATE_TEMPLATE.replace("{size}", mb.toString())

    /** Shown when the speech model could not be downloaded; the download button in Breaker tries again. */
    const val DOWNLOAD_FAILED: String = "Could not download the speech model. Open Breaker to retry."

    /** Shown when the phone has too little free space for the speech model; the download button in Breaker tries again once space is free. */
    const val DOWNLOAD_NO_SPACE: String = "Not enough free space for the speech model. Free up some space."

    /** Shown once every byte of the speech model is in, while the archive is checked. */
    const val CHECKING: String = "Checking the speech model."

    /** Progress while the speech model downloads and its total is known; the placeholders are megabytes. */
    private const val PROGRESS_TEMPLATE: String = "Downloading the speech model: {done} of {total} MB."

    /** Progress while the speech model downloads and its total is not known; the placeholder is megabytes so far. */
    private const val PROGRESS_UNKNOWN_TEMPLATE: String = "Downloading the speech model: {done} MB so far."

    /** The progress sentence for [doneMb] of [totalMb] megabytes. */
    fun progressFor(doneMb: Int, totalMb: Int): String =
        PROGRESS_TEMPLATE.replace("{done}", doneMb.toString()).replace("{total}", totalMb.toString())

    /** The progress sentence for [doneMb] megabytes when the total is not known. */
    fun progressUnknownFor(doneMb: Int): String = PROGRESS_UNKNOWN_TEMPLATE.replace("{done}", doneMb.toString())

    /** Whole megabytes received; any part of a megabyte is dropped. MB means 1,000,000 bytes, the unit Android shows. */
    fun doneMb(bytes: Long): Int = (bytes / 1_000_000L).toInt()

    /** The size of a download in megabytes, rounded up, so the ask never names less than is used. */
    fun askMb(bytes: Long): Int = ((bytes + 999_999L) / 1_000_000L).toInt()

    /** The total in megabytes, to the nearest whole megabyte. MB means 1,000,000 bytes, the unit Android shows. */
    fun totalMb(bytes: Long): Int = ((bytes + 500_000L) / 1_000_000L).toInt()
}
