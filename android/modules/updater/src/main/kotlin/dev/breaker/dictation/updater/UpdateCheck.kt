package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.shared.api.UpdateManifest

/**
 * One update check: fetch the latest manifest, compare its version code with the installed one,
 * and say what was found. No schedule (the caller decides when), no download, no signature
 * check, no install. It blocks and never throws: a check that cannot finish is
 * [UpdateCheckResult.Failed] with a fixed [CheckReasons] sentence.
 *
 * The installed code and name are read on every check, from the app.
 */
internal class UpdateCheck(
    private val fetch: ManifestFetch,
    private val installedVersionCode: () -> Long,
    private val installedVersionName: () -> String,
    private val onOffer: (ReleaseInfo, Long) -> Unit = { _, _ -> },
    private val onNoOffer: () -> Unit = { },
) {
    fun check(): UpdateCheckResult =
        try {
            when (val outcome = fetch.fetch()) {
                is FetchOutcome.Manifest -> decide(outcome.manifest)
                FetchOutcome.NoRelease -> upToDate()
                is FetchOutcome.Failed -> UpdateCheckResult.Failed(outcome.reason)
            }
        } catch (_: Exception) {
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED)
        }

    private fun decide(manifest: UpdateManifest): UpdateCheckResult =
        when (val decision = UpdateDecision.of(installedVersionCode(), manifest)) {
            is UpdateDecision.Newer -> {
                recordOffer(decision.release, manifest.versionCode)
                UpdateCheckResult.Available(decision.release)
            }
            UpdateDecision.NotNewer -> upToDate()
            UpdateDecision.Unusable -> UpdateCheckResult.Failed(CheckReasons.UNUSABLE)
        }

    /**
     * The up-to-date answer. The name is read first, so a check that fails on it does not call the
     * hook. A hook that throws changes no answer.
     */
    private fun upToDate(): UpdateCheckResult {
        val answer = UpdateCheckResult.UpToDate(installedVersionName())
        try {
            onNoOffer()
        } catch (_: Exception) {
            // best effort: the answer does not depend on the hook
        }
        return answer
    }

    /**
     * Hands the code of this offer to the install side. A recorder that throws changes no answer; an offer
     * without a recorded code is refused at the install.
     */
    private fun recordOffer(release: ReleaseInfo, versionCode: Long) {
        try {
            onOffer(release, versionCode)
        } catch (_: Exception) {
            // best effort: the install refuses an offer that has no recorded code
        }
    }
}
