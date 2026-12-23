package dev.breaker.dictation.updater

import java.io.File

/** The one sentence the code step gives: the code is missing, cannot be read, or differs from the offer. */
internal object ApkVersionCodeReasons {
    const val MISMATCH = "the downloaded update is not the build the server offered"
}

/**
 * The version code of the last offer, keyed by the version, the digest and the address that offer named.
 * One slot, in memory: a new offer replaces the one before it. The slot of a new process is empty, and an
 * install refuses until a check makes an offer or [OfferKeeper.held] gives the kept offer back.
 */
internal class OfferedVersionCodes {
    @Volatile
    private var held: HeldCode? = null

    fun record(version: String, sha256: String, apkUrl: String, versionCode: Long) {
        held = HeldCode(version, sha256, apkUrl, versionCode)
    }

    fun codeFor(version: String, sha256: String, apkUrl: String): Long? {
        val offer = held ?: return null
        val same = offer.version == version && offer.sha256 == sha256 && offer.apkUrl == apkUrl
        return if (same) offer.versionCode else null
    }

    private class HeldCode(
        val version: String,
        val sha256: String,
        val apkUrl: String,
        val versionCode: Long,
    )
}

/**
 * The last step before a file is ready. It runs only on [UpdateVerificationResult.Ready], so the download, the
 * digest and the signature have all passed before the APK's own version code is read. The file is ready only
 * when that code equals the code the offer carried. A missing offer, a code that cannot be read, a code that
 * differs, and an exception from either source all delete the file and refuse with [ApkVersionCodeReasons.MISMATCH].
 *
 * Never throws.
 */
internal class ApkVersionCodeCheck(
    private val offeredCode: (version: String, sha256: String, apkUrl: String) -> Long?,
    private val readOwnCode: (File) -> Long?,
) {

    fun check(
        ready: UpdateVerificationResult.Ready,
        version: String,
        apkUrl: String,
        sha256: String,
    ): UpdateVerificationResult {
        val file = ready.file
        val offered: Long? = try {
            offeredCode(version, sha256, apkUrl)
        } catch (_: Exception) {
            null
        }
        if (offered == null) return refuse(file)
        val own: Long? = try {
            readOwnCode(file)
        } catch (_: Exception) {
            null
        }
        if (own == null || own != offered) return refuse(file)
        return ready
    }

    private fun refuse(file: File): UpdateVerificationResult {
        discard(file)
        return UpdateVerificationResult.Refused(ApkVersionCodeReasons.MISMATCH)
    }

    /** Deletes the file; a file that cannot be deleted changes no answer. */
    private fun discard(file: File) {
        try {
            file.delete()
        } catch (_: Exception) {
            // best effort: the refusal does not depend on the delete
        }
    }
}
