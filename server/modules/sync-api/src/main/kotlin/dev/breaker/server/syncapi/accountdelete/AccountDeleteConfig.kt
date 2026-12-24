package dev.breaker.server.syncapi.accountdelete

import java.net.URI

private const val ENV_SWITCH = "BREAKER_TRAINING"
private const val ENV_TRAINING_URL = "BREAKER_SYNC_API_TRAINING_URL"
private const val ENV_TRAINING_DATA = "BREAKER_SYNC_API_TRAINING_DATA"
private const val ENV_WHISPER_HEALTH_URL = "BREAKER_WHISPER_HEALTH_URL"
private const val ERASE_PATH = "/internal/v1/account-erase"
private const val HEALTH_SUFFIX = "/health"

/** What this server knows about the training server, as far as deleting an account goes. */
internal sealed interface TrainingPart {
    /** Training runs and is asked. With no usable address it counts as not answering. */
    data class On(val eraseUrl: String?) : TrainingPart

    /**
     * Training is off and never held a recording, so there is nothing to ask for. Its address is still looked
     * at: see [TrainingTry].
     */
    data class NeverUsed(val eraseUrl: String?) : TrainingPart

    /** Recordings may be there and cannot be removed: no account is deleted. */
    data object NotKnown : TrainingPart
}

internal data class AccountDeleteConfig(val whisperEraseUrl: String?, val training: TrainingPart) {
    companion object {
        /**
         * Never throws: a setting that cannot be read only makes a delete refuse or fail, it never stops the
         * server from starting. Only the exact words count, so a mistyped switch refuses instead of skipping
         * training.
         */
        fun fromEnv(env: Map<String, String>): AccountDeleteConfig {
            val training = when (env[ENV_SWITCH].orEmpty()) {
                "on" -> TrainingPart.On(eraseUrlUnder(env[ENV_TRAINING_URL]))
                "off", "" -> if (env[ENV_TRAINING_DATA] == "never") {
                    TrainingPart.NeverUsed(eraseUrlUnder(env[ENV_TRAINING_URL]))
                } else {
                    TrainingPart.NotKnown
                }
                else -> TrainingPart.NotKnown
            }
            return AccountDeleteConfig(whisperEraseUrl(env[ENV_WHISPER_HEALTH_URL]), training)
        }

        // The speech queue has one address setting, the one of its health check.
        private fun whisperEraseUrl(health: String?): String? {
            val url = health?.trim()?.trimEnd('/') ?: return null
            if (!url.endsWith(HEALTH_SUFFIX)) return null
            return eraseUrlUnder(url.removeSuffix(HEALTH_SUFFIX))
        }

        // The trailing slash is taken off first: a doubled slash is another path to the other server.
        private fun eraseUrlUnder(base: String?): String? {
            val url = base?.trim()?.trimEnd('/') ?: return null
            val uri = try {
                URI(url)
            } catch (_: Exception) {
                return null
            }
            val plain = (uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) &&
                uri.host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
            return if (plain) url + ERASE_PATH else null
        }
    }
}
