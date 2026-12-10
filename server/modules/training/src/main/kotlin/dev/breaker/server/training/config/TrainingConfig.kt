package dev.breaker.server.training.config

/**
 * Configuration of the training service, read from environment variables (BREAKER_TRAINING_*).
 *
 * - BREAKER_TRAINING_HOST: optional, default "127.0.0.1" (the only default for an address).
 * - BREAKER_TRAINING_PORT: required, a whole number in 1..65535.
 * - BREAKER_TRAINING_DB: required, the SQLite file (or ":memory:"), not blank.
 * - BREAKER_TRAINING_WORK_DIR: required, the folder each job's samples are written to for the
 *   trainer, not blank.
 * - BREAKER_TRAINING_SYNC_API_URL: required, http or https with a host (sync-api's internal listener).
 * - BREAKER_TRAINING_SYNC_API_SERVICE_KEY: the service key itself, not blank. Its value is never printed.
 * - BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE: the path of the key file sync-api makes, read once here
 *   with sync-api's rules (ServiceKeyFileReader). Exactly one of the key and the key file must be set.
 * - BREAKER_TRAINING_SPOOL_IN and BREAKER_TRAINING_SPOOL_OUT: optional, the two shared folders of the
 *   trainer runner: the folder the job folders are written to, and the folder the runner writes its
 *   status and archive to. Both or neither; one alone refuses. Neither means no trainer: a job with
 *   enough samples ends failed with training_error.
 * - BREAKER_TRAINING_TRAINER_TIMEOUT_S: optional, default 3600, accepted 1..86400.
 * - BREAKER_TRAINING_RATE_LIMITS: optional, "on" (default) or "off".
 *
 * A missing or bad value throws IllegalStateException with a message that names the variable
 * and never carries the service key.
 */
data class TrainingConfig(
    val bindAddress: String,
    val port: Int,
    val databasePath: String,
    val workDir: String,
    val syncApiBaseUrl: String,
    val syncApiServiceKey: String,
    val spoolIn: String?,
    val spoolOut: String?,
    val trainerTimeoutSeconds: Int,
    val rateLimitsOn: Boolean,
) {
    // The key is a secret: a printed config must never show it.
    override fun toString(): String =
        "TrainingConfig(bindAddress=$bindAddress, port=$port, databasePath=$databasePath, workDir=$workDir, " +
            "syncApiBaseUrl=$syncApiBaseUrl, syncApiServiceKey=<hidden>, spoolIn=$spoolIn, spoolOut=$spoolOut, " +
            "trainerTimeoutSeconds=$trainerTimeoutSeconds, rateLimitsOn=$rateLimitsOn)"

    companion object {
        const val ENV_HOST = "BREAKER_TRAINING_HOST"
        const val ENV_PORT = "BREAKER_TRAINING_PORT"
        const val ENV_DB = "BREAKER_TRAINING_DB"
        const val ENV_WORK_DIR = "BREAKER_TRAINING_WORK_DIR"
        const val ENV_SYNC_API_URL = "BREAKER_TRAINING_SYNC_API_URL"
        const val ENV_SYNC_API_SERVICE_KEY = "BREAKER_TRAINING_SYNC_API_SERVICE_KEY"
        const val ENV_SYNC_API_SERVICE_KEY_FILE = "BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE"
        const val ENV_SPOOL_IN = "BREAKER_TRAINING_SPOOL_IN"
        const val ENV_SPOOL_OUT = "BREAKER_TRAINING_SPOOL_OUT"
        const val ENV_TRAINER_TIMEOUT = "BREAKER_TRAINING_TRAINER_TIMEOUT_S"
        const val ENV_RATE_LIMITS = "BREAKER_TRAINING_RATE_LIMITS"
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_TRAINER_TIMEOUT_SECONDS = 3600
        private const val MAX_TRAINER_TIMEOUT_SECONDS = 86_400

        fun fromEnv(env: Map<String, String> = System.getenv()): TrainingConfig {
            val host = env[ENV_HOST]?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
            val portText = env[ENV_PORT] ?: throw IllegalStateException("$ENV_PORT is not set")
            val port = portText.trim().toIntOrNull()
                ?: throw IllegalStateException("$ENV_PORT is not a whole number")
            if (port !in 1..65535) throw IllegalStateException("$ENV_PORT is not in 1..65535")
            val db = required(env, ENV_DB)
            val workDir = required(env, ENV_WORK_DIR)
            val syncUrl = required(env, ENV_SYNC_API_URL)
            if (!isHttpUrl(syncUrl)) throw IllegalStateException("$ENV_SYNC_API_URL is not an http or https address with a host")
            val key = readServiceKey(env)
            val spoolIn = env[ENV_SPOOL_IN]?.let { value -> spoolFolder(value, ENV_SPOOL_IN) }
            val spoolOut = env[ENV_SPOOL_OUT]?.let { value -> spoolFolder(value, ENV_SPOOL_OUT) }
            if ((spoolIn == null) != (spoolOut == null)) {
                throw IllegalStateException("$ENV_SPOOL_IN and $ENV_SPOOL_OUT must be set together, or neither")
            }
            val timeout = env[ENV_TRAINER_TIMEOUT]?.let { value ->
                val parsed = value.trim().toIntOrNull()
                    ?: throw IllegalStateException("$ENV_TRAINER_TIMEOUT is not a whole number")
                if (parsed !in 1..MAX_TRAINER_TIMEOUT_SECONDS) {
                    throw IllegalStateException("$ENV_TRAINER_TIMEOUT is not in 1..$MAX_TRAINER_TIMEOUT_SECONDS")
                }
                parsed
            } ?: DEFAULT_TRAINER_TIMEOUT_SECONDS
            val limitsOn = when (env[ENV_RATE_LIMITS]?.trim()?.lowercase()) {
                null, "on" -> true
                "off" -> false
                else -> throw IllegalStateException("$ENV_RATE_LIMITS is not on or off")
            }
            return TrainingConfig(host, port, db, workDir, syncUrl, key, spoolIn, spoolOut, timeout, limitsOn)
        }

        /** The key from exactly one of the key and the key file; neither or both refuses, naming both. */
        private fun readServiceKey(env: Map<String, String>): String {
            val key = env[ENV_SYNC_API_SERVICE_KEY]
            val file = env[ENV_SYNC_API_SERVICE_KEY_FILE]
            if (key != null && file != null) {
                throw IllegalStateException("$ENV_SYNC_API_SERVICE_KEY and $ENV_SYNC_API_SERVICE_KEY_FILE are both set; set only one")
            }
            if (file != null) {
                if (file.isBlank()) throw IllegalStateException("$ENV_SYNC_API_SERVICE_KEY_FILE is set but blank")
                return ServiceKeyFileReader.read(ENV_SYNC_API_SERVICE_KEY_FILE, java.nio.file.Paths.get(file.trim()))
            }
            if (key == null) throw IllegalStateException("$ENV_SYNC_API_SERVICE_KEY is not set (set it or $ENV_SYNC_API_SERVICE_KEY_FILE)")
            if (key.isBlank()) throw IllegalStateException("$ENV_SYNC_API_SERVICE_KEY is blank")
            return key.trim()
        }

        /** A spool folder path: not blank, trimmed. */
        private fun spoolFolder(value: String, name: String): String {
            if (value.isBlank()) throw IllegalStateException("$name is blank")
            return value.trim()
        }

        private fun required(env: Map<String, String>, name: String): String {
            val value = env[name] ?: throw IllegalStateException("$name is not set")
            if (value.isBlank()) throw IllegalStateException("$name is blank")
            return value.trim()
        }

        private fun isHttpUrl(text: String): Boolean {
            val uri = try {
                java.net.URI(text)
            } catch (_: java.net.URISyntaxException) {
                return false
            }
            val scheme = uri.scheme?.lowercase()
            return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        }
    }
}
