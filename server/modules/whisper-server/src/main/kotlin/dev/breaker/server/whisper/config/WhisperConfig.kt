package dev.breaker.server.whisper.config

/**
 * Configuration for the whisper-server, read from environment variables.
 *
 * Env var names follow one scheme: BREAKER_<SERVICE>_<THING>:
 * - BREAKER_WHISPER_HOST: optional, default "127.0.0.1" (the only allowed default)
 * - BREAKER_WHISPER_PORT: required, must parse to Int in 1..65535
 * - BREAKER_WHISPER_DB: required, must be non-blank
 * - BREAKER_WHISPER_FORWARDER_URL: required, must be non-blank, http/https + host
 * - BREAKER_WHISPER_FORWARDER_MODEL: optional, default "whisper-1": the model name sent with every job, for the
 *   saved service too; 1 to 128 printable ASCII characters (trimmed)
 * - BREAKER_WHISPER_RESULT_TTL_S: optional, default 600 (seconds), accepted range 1..86400; a
 *   present but blank/negative/unparseable value refuses
 * - BREAKER_WHISPER_SYNC_API_URL: required, must be non-blank, http/https + host
 * - BREAKER_WHISPER_SYNC_API_SERVICE_KEY: the service key itself; exactly one of it and
 *   BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE must be set, and a present value must be non-blank
 * - BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE: the path of the key file sync-api makes; read once
 *   here with sync-api's own rules (ServiceKeyFileReader): owner-only, at most 44 bytes, exactly 43
 *   URL-safe characters with one trailing newline allowed
 * - BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN: optional, off when absent; a present value must
 *   parse to a whole number in 1..10000 (requests per minute per agent token); blank, zero,
 *   negative, non-number or above 10000 refuses at start naming the variable
 * - BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN: optional, off when absent; a present value must
 *   parse to a whole number in 1..10000 (requests per minute per account, applied to
 *   session and agent tokens alike); blank, zero, negative, non-number or above 10000
 *   refuses at start naming the variable
 * - BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN: optional, default 120; a present value must
 *   parse to a whole number in 1..10000 (requests per minute per account, applied to
 *   session tokens on GET /v1/jobs/{job_id}); blank, zero, negative, non-number or above
 *   10000 refuses at start naming the variable; ABSENT means the default 120, NOT off.
 * - BREAKER_WHISPER_WORD_TIMESTAMPS: optional, default false; a present value must be true or
 *   false (trimmed, case-insensitive); anything else refuses at start naming the variable
 * - BREAKER_WHISPER_WORKERS: optional, default 1; a present value must be a whole number in 1..16
 *   (trimmed): how many jobs may be processing at once, never two of one account (ADR-052); blank,
 *   zero, negative, non-number or above 16 refuses at start naming the variable
 * - BREAKER_WHISPER_SEALED_RETENTION_S: optional, default 86400 (seconds), range 60..604800; outside it refuses
 * - BREAKER_WHISPER_SEALED_RETRY_S: optional, default 30 (seconds), range 1..3600; outside it refuses
 * - BREAKER_WHISPER_MAX_BODY_BYTES: optional, default 27262976 (26 MiB), a whole number in
 *   1..67108864 (trimmed): the largest declared length of an upload request
 * - BREAKER_WHISPER_MAX_QUEUED_JOBS: optional, default 200, a whole number in 1..100000
 *   (trimmed): how many jobs of all accounts may be queued
 * - BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT: optional, default 20, a whole number in
 *   1..100000 (trimmed): how many jobs of one account may be queued
 * - BREAKER_WHISPER_FORWARD_TIMEOUT_S: optional, default 300 (seconds), a whole number in 10..3600
 *   (trimmed): how long one call to the transcription service may take. The phone does not wait
 *   that long: it gives up after its own server wait, 10 seconds unless changed, 60 at most. The time is for
 *   the website, for other clients and for the job itself.
 *
 * Parsing rules:
 * - Missing/bad BREAKER_WHISPER_PORT refuses with a message naming BREAKER_WHISPER_PORT
 * - Missing/bad BREAKER_WHISPER_DB refuses with a message naming BREAKER_WHISPER_DB
 * - Missing/bad BREAKER_WHISPER_FORWARDER_URL refuses with a message naming BREAKER_WHISPER_FORWARDER_URL
 * - Missing BREAKER_WHISPER_FORWARDER_MODEL defaults to "whisper-1"; a blank or too long value, or one with
 *   another character, refuses with a message naming the variable and not the value
 * - Missing BREAKER_WHISPER_HOST defaults to "127.0.0.1"
 * - Missing BREAKER_WHISPER_RESULT_TTL_S defaults to 600; a present but blank/negative/unparseable
 *   value, or one outside 1..86400, refuses with a message naming BREAKER_WHISPER_RESULT_TTL_S
 * - Port out of range refuses with a message naming BREAKER_WHISPER_PORT
 * - Missing/blank BREAKER_WHISPER_SYNC_API_URL refuses with a message naming BREAKER_WHISPER_SYNC_API_URL
 * - Missing/blank BREAKER_WHISPER_SYNC_API_SERVICE_KEY refuses with a message naming
 *   BREAKER_WHISPER_SYNC_API_SERVICE_KEY
 * - Missing BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN means the rate limit is off; a present but
 *   blank/non-number/zero/negative/above-10000 value refuses with a message naming
 *   BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN
 * - Missing BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN means the rate limit is off; a present but
 *   blank/non-number/zero/negative/above-10000 value refuses with a message naming
 *   BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN
 * - Missing BREAKER_WHISPER_WORD_TIMESTAMPS defaults to false; a present value other than true or
 *   false refuses with a message naming BREAKER_WHISPER_WORD_TIMESTAMPS
 * - Missing BREAKER_WHISPER_SEALED_RETENTION_S defaults to 86400; a blank, non-number or out-of-range value refuses naming it
 * - Missing BREAKER_WHISPER_SEALED_RETRY_S defaults to 30; a blank, non-number or out-of-range value refuses naming it
 * - Missing BREAKER_WHISPER_MAX_BODY_BYTES, BREAKER_WHISPER_MAX_QUEUED_JOBS or
 *   BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT takes its default; a blank, non-number or
 *   out-of-range value refuses with a message naming the variable
 * - Missing BREAKER_WHISPER_FORWARD_TIMEOUT_S defaults to 300; a blank, non-number or out-of-range value refuses naming it
 */
data class WhisperConfig(
    val bindAddress: String,
    val port: Int,
    val databasePath: String,
    val forwarderBaseUrl: String,
    val resultTtlSeconds: Int = DEFAULT_RESULT_TTL_SECONDS,
    val agentRateLimitPerMin: Int? = null,
    val userRateLimitPerMin: Int? = null,
    val syncApiBaseUrl: String = "",
    val syncApiServiceKey: String = "",
    val wordTimestamps: Boolean = false,
    val workers: Int = 1,
    val pollRateLimitPerMin: Int = DEFAULT_POLL_RATE_LIMIT,
    val sealedRetentionSeconds: Int = DEFAULT_SEALED_RETENTION_SECONDS,
    val sealedRetrySeconds: Int = DEFAULT_SEALED_RETRY_SECONDS,
    val maxRequestBodyBytes: Int = DEFAULT_MAX_REQUEST_BODY_BYTES,
    val maxQueuedJobs: Int = DEFAULT_MAX_QUEUED_JOBS,
    val maxQueuedJobsPerAccount: Int = DEFAULT_MAX_QUEUED_JOBS_PER_ACCOUNT,
    val forwardTimeoutSeconds: Int = DEFAULT_FORWARD_TIMEOUT_SECONDS,
    val forwarderModel: String = DEFAULT_FORWARDER_MODEL,
) {
    // The generated data-class toString would print the service key: it never appears in text.
    override fun toString(): String =
        "WhisperConfig(bindAddress=$bindAddress, port=$port, databasePath=$databasePath, " +
            "forwarderBaseUrl=$forwarderBaseUrl, resultTtlSeconds=$resultTtlSeconds, " +
            "agentRateLimitPerMin=$agentRateLimitPerMin, userRateLimitPerMin=$userRateLimitPerMin, " +
            "syncApiBaseUrl=$syncApiBaseUrl, syncApiServiceKey=<redacted>, wordTimestamps=$wordTimestamps, " +
            "workers=$workers, pollRateLimitPerMin=$pollRateLimitPerMin, " +
            "sealedRetentionSeconds=$sealedRetentionSeconds, sealedRetrySeconds=$sealedRetrySeconds, " +
            "maxRequestBodyBytes=$maxRequestBodyBytes, maxQueuedJobs=$maxQueuedJobs, " +
            "maxQueuedJobsPerAccount=$maxQueuedJobsPerAccount, forwardTimeoutSeconds=$forwardTimeoutSeconds, " +
            "forwarderModel=$forwarderModel)"

    companion object {
        const val ENV_HOST = "BREAKER_WHISPER_HOST"
        const val ENV_PORT = "BREAKER_WHISPER_PORT"
        const val ENV_DB = "BREAKER_WHISPER_DB"
        const val ENV_FORWARDER_URL = "BREAKER_WHISPER_FORWARDER_URL"
        const val ENV_FORWARDER_MODEL = "BREAKER_WHISPER_FORWARDER_MODEL"
        const val ENV_RESULT_TTL = "BREAKER_WHISPER_RESULT_TTL_S"
        const val ENV_SYNC_API_URL = "BREAKER_WHISPER_SYNC_API_URL"
        const val ENV_SYNC_API_SERVICE_KEY = "BREAKER_WHISPER_SYNC_API_SERVICE_KEY"
        const val ENV_SYNC_API_SERVICE_KEY_FILE = "BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE"
        const val ENV_AGENT_RATE_LIMIT = "BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN"
        const val ENV_USER_RATE_LIMIT = "BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN"
        const val ENV_WORD_TIMESTAMPS = "BREAKER_WHISPER_WORD_TIMESTAMPS"
        const val ENV_WORKERS = "BREAKER_WHISPER_WORKERS"
        const val ENV_POLL_RATE_LIMIT = "BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN"
        const val ENV_SEALED_RETENTION = "BREAKER_WHISPER_SEALED_RETENTION_S"
        const val ENV_SEALED_RETRY = "BREAKER_WHISPER_SEALED_RETRY_S"
        const val ENV_MAX_REQUEST_BODY = "BREAKER_WHISPER_MAX_BODY_BYTES"
        const val ENV_MAX_QUEUED_JOBS = "BREAKER_WHISPER_MAX_QUEUED_JOBS"
        const val ENV_MAX_QUEUED_JOBS_PER_ACCOUNT = "BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT"
        const val ENV_FORWARD_TIMEOUT = "BREAKER_WHISPER_FORWARD_TIMEOUT_S"
        const val DEFAULT_MAX_REQUEST_BODY_BYTES = 26 * 1024 * 1024
        const val DEFAULT_MAX_QUEUED_JOBS = 200
        const val DEFAULT_MAX_QUEUED_JOBS_PER_ACCOUNT = 20
        private const val MIN_MAX_REQUEST_BODY_BYTES = 1
        private const val MAX_MAX_REQUEST_BODY_BYTES = 64 * 1024 * 1024
        private const val MIN_MAX_QUEUED_JOBS = 1
        private const val MAX_MAX_QUEUED_JOBS = 100_000
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_FORWARDER_MODEL = "whisper-1"
        private const val MAX_FORWARDER_MODEL_LENGTH = 128
        const val DEFAULT_RESULT_TTL_SECONDS = 600
        const val DEFAULT_SEALED_RETENTION_SECONDS = 86_400
        const val DEFAULT_SEALED_RETRY_SECONDS = 30
        const val DEFAULT_FORWARD_TIMEOUT_SECONDS = 300
        private const val MIN_FORWARD_TIMEOUT_SECONDS = 10
        private const val MAX_FORWARD_TIMEOUT_SECONDS = 3_600
        private const val MIN_RESULT_TTL_SECONDS = 1
        private const val MAX_RESULT_TTL_SECONDS = 86_400
        private const val MIN_AGENT_RATE_LIMIT = 1
        private const val MAX_AGENT_RATE_LIMIT = 10_000
        private const val MIN_USER_RATE_LIMIT = 1
        private const val MAX_USER_RATE_LIMIT = 10_000

        private const val MIN_WORKERS = 1
        private const val MAX_WORKERS = 16

        private const val MIN_PORT = 1
        private const val MAX_PORT = 65535

        private const val DEFAULT_POLL_RATE_LIMIT = 120
        private const val MIN_POLL_RATE_LIMIT = 1
        private const val MAX_POLL_RATE_LIMIT = 10_000

        private const val MIN_SEALED_RETENTION_SECONDS = 60
        private const val MAX_SEALED_RETENTION_SECONDS = 604_800
        private const val MIN_SEALED_RETRY_SECONDS = 1
        private const val MAX_SEALED_RETRY_SECONDS = 3_600

        /**
         * The service key from exactly one of [ENV_SYNC_API_SERVICE_KEY] (the key) and
         * [ENV_SYNC_API_SERVICE_KEY_FILE] (the key file sync-api makes). Neither or both refuses,
         * naming both; no refusal ever carries the key.
         */
        private fun readServiceKey(env: Map<String, String>): String {
            val key = env[ENV_SYNC_API_SERVICE_KEY]
            val file = env[ENV_SYNC_API_SERVICE_KEY_FILE]
            if (key != null && file != null) {
                throw IllegalStateException(
                    "$ENV_SYNC_API_SERVICE_KEY and $ENV_SYNC_API_SERVICE_KEY_FILE are both set; set only one",
                )
            }
            if (file != null) {
                if (file.isBlank()) throw IllegalStateException("$ENV_SYNC_API_SERVICE_KEY_FILE is set but blank")
                return ServiceKeyFileReader.read(ENV_SYNC_API_SERVICE_KEY_FILE, java.nio.file.Paths.get(file))
            }
            return key?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException(
                    "$ENV_SYNC_API_SERVICE_KEY is not set (set it or $ENV_SYNC_API_SERVICE_KEY_FILE)",
                )
        }

        /**
         * Reads the configuration from the environment.
         * Throws IllegalStateException with a message naming the offending variable on any problem.
         */
        fun fromEnv(env: Map<String, String> = System.getenv()): WhisperConfig {
            val bindAddress = env[ENV_HOST]?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST

            val portStr = env[ENV_PORT]
                ?: throw IllegalStateException("$ENV_PORT is not set")
            val port = portStr.toIntOrNull()
                ?: throw IllegalStateException("$ENV_PORT is not a number: $portStr")
            if (port !in MIN_PORT..MAX_PORT) {
                throw IllegalStateException("$ENV_PORT is out of range ($MIN_PORT..$MAX_PORT): $port")
            }

            val databasePath = env[ENV_DB]
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("$ENV_DB is not set")

            val forwarderUrl = env[ENV_FORWARDER_URL]
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("$ENV_FORWARDER_URL is not set")
            val uri = try {
                java.net.URI(forwarderUrl)
            } catch (e: java.net.URISyntaxException) {
                throw IllegalStateException("$ENV_FORWARDER_URL is not a valid URL")
            }
            if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
                throw IllegalStateException("$ENV_FORWARDER_URL must have an http or https scheme and a host, got scheme: ${uri.scheme}")
            }
            // A userinfo component (user:pass@) is refused at config time: it can carry
            // credentials into the downstream URL and hide a misconfigured proxy. The scheme
            // and host checks above are unchanged.
            if (uri.userInfo != null) {
                throw IllegalStateException("$ENV_FORWARDER_URL must not carry userinfo (user:pass@)")
            }

            val resultTtlRaw = env[ENV_RESULT_TTL]
            val resultTtlSeconds = if (resultTtlRaw == null) {
                DEFAULT_RESULT_TTL_SECONDS
            } else {
                val parsed = resultTtlRaw.toIntOrNull()
                    ?: throw IllegalStateException("$ENV_RESULT_TTL is not a number: $resultTtlRaw")
                if (parsed < MIN_RESULT_TTL_SECONDS) {
                    throw IllegalStateException("$ENV_RESULT_TTL must be at least $MIN_RESULT_TTL_SECONDS seconds: $resultTtlRaw")
                }
                if (parsed > MAX_RESULT_TTL_SECONDS) {
                    throw IllegalStateException("$ENV_RESULT_TTL must be at most $MAX_RESULT_TTL_SECONDS seconds: $resultTtlRaw")
                }
                parsed
            }

            val agentRateLimitRaw = env[ENV_AGENT_RATE_LIMIT]
            val agentRateLimitPerMin = if (agentRateLimitRaw == null) {
                null
            } else {
                val parsed = agentRateLimitRaw.trim().toIntOrNull()
                    ?: throw IllegalStateException(
                "$ENV_AGENT_RATE_LIMIT is not a number: $agentRateLimitRaw"
            )
                if (parsed < MIN_AGENT_RATE_LIMIT) {
                    throw IllegalStateException(
                        "$ENV_AGENT_RATE_LIMIT must be at least $MIN_AGENT_RATE_LIMIT: $agentRateLimitRaw"
                    )
                }
                if (parsed > MAX_AGENT_RATE_LIMIT) {
                    throw IllegalStateException(
                        "$ENV_AGENT_RATE_LIMIT must be at most $MAX_AGENT_RATE_LIMIT: $agentRateLimitRaw"
                    )
                }
                parsed
            }

            val userRateLimitRaw = env[ENV_USER_RATE_LIMIT]
            val userRateLimitPerMin = if (userRateLimitRaw == null) {
                null
            } else {
                val parsed = userRateLimitRaw.trim().toIntOrNull()
                    ?: throw IllegalStateException(
                "$ENV_USER_RATE_LIMIT is not a number: $userRateLimitRaw"
            )
                if (parsed < MIN_USER_RATE_LIMIT) {
                    throw IllegalStateException(
                        "$ENV_USER_RATE_LIMIT must be at least $MIN_USER_RATE_LIMIT: $userRateLimitRaw"
                    )
                }
                if (parsed > MAX_USER_RATE_LIMIT) {
                    throw IllegalStateException(
                        "$ENV_USER_RATE_LIMIT must be at most $MAX_USER_RATE_LIMIT: $userRateLimitRaw"
                    )
                }
                parsed
            }

            val pollRateLimitRaw = env[ENV_POLL_RATE_LIMIT]
            val pollRateLimitPerMin = if (pollRateLimitRaw == null) {
                DEFAULT_POLL_RATE_LIMIT
            } else {
                val parsed = pollRateLimitRaw.trim().toIntOrNull()
                    ?: throw IllegalStateException(
                "$ENV_POLL_RATE_LIMIT is not a number: $pollRateLimitRaw"
            )
                if (parsed < MIN_POLL_RATE_LIMIT) {
                    throw IllegalStateException(
                        "$ENV_POLL_RATE_LIMIT must be at least $MIN_POLL_RATE_LIMIT: $pollRateLimitRaw"
                    )
                }
                if (parsed > MAX_POLL_RATE_LIMIT) {
                    throw IllegalStateException(
                        "$ENV_POLL_RATE_LIMIT must be at most $MAX_POLL_RATE_LIMIT: $pollRateLimitRaw"
                    )
                }
                parsed
            }

            val wordTimestampsRaw = env[ENV_WORD_TIMESTAMPS]
            val wordTimestamps = if (wordTimestampsRaw == null) {
                false
            } else {
                when (wordTimestampsRaw.trim().lowercase()) {
                    "true" -> true
                    "false" -> false
                    else -> throw IllegalStateException(
                        "$ENV_WORD_TIMESTAMPS must be true or false: $wordTimestampsRaw"
                    )
                }
            }

            val workersRaw = env[ENV_WORKERS]
            val workers = if (workersRaw == null) {
                MIN_WORKERS
            } else {
                val parsed = workersRaw.trim().toIntOrNull()
                    ?: throw IllegalStateException("$ENV_WORKERS is not a whole number: $workersRaw")
                if (parsed !in MIN_WORKERS..MAX_WORKERS) {
                    throw IllegalStateException("$ENV_WORKERS must be from $MIN_WORKERS to $MAX_WORKERS: $workersRaw")
                }
                parsed
            }

            val sealedRetentionRaw = env[ENV_SEALED_RETENTION]
            val sealedRetentionSeconds = if (sealedRetentionRaw == null) {
                DEFAULT_SEALED_RETENTION_SECONDS
            } else {
                val parsed = sealedRetentionRaw.trim().toIntOrNull()
                    ?: throw IllegalStateException("$ENV_SEALED_RETENTION is not a number: $sealedRetentionRaw")
                if (parsed < MIN_SEALED_RETENTION_SECONDS) {
                    throw IllegalStateException(
                        "$ENV_SEALED_RETENTION must be at least $MIN_SEALED_RETENTION_SECONDS: $sealedRetentionRaw"
                    )
                }
                if (parsed > MAX_SEALED_RETENTION_SECONDS) {
                    throw IllegalStateException(
                        "$ENV_SEALED_RETENTION must be at most $MAX_SEALED_RETENTION_SECONDS: $sealedRetentionRaw"
                    )
                }
                parsed
            }

            val sealedRetryRaw = env[ENV_SEALED_RETRY]
            val sealedRetrySeconds = if (sealedRetryRaw == null) {
                DEFAULT_SEALED_RETRY_SECONDS
            } else {
                val parsed = sealedRetryRaw.trim().toIntOrNull()
                    ?: throw IllegalStateException("$ENV_SEALED_RETRY is not a number: $sealedRetryRaw")
                if (parsed < MIN_SEALED_RETRY_SECONDS) {
                    throw IllegalStateException(
                        "$ENV_SEALED_RETRY must be at least $MIN_SEALED_RETRY_SECONDS: $sealedRetryRaw"
                    )
                }
                if (parsed > MAX_SEALED_RETRY_SECONDS) {
                    throw IllegalStateException(
                        "$ENV_SEALED_RETRY must be at most $MAX_SEALED_RETRY_SECONDS: $sealedRetryRaw"
                    )
                }
                parsed
            }

            val syncApiUrl = env[ENV_SYNC_API_URL]
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("$ENV_SYNC_API_URL is not set")
            val syncApiUri = try {
                java.net.URI(syncApiUrl)
            } catch (e: java.net.URISyntaxException) {
                throw IllegalStateException("$ENV_SYNC_API_URL is not a valid URL")
            }
            if (syncApiUri.scheme !in setOf("http", "https") || syncApiUri.host.isNullOrBlank()) {
                throw IllegalStateException("$ENV_SYNC_API_URL must have an http or https scheme and a host, got scheme: ${syncApiUri.scheme}")
            }
            // The sync-api URL carries the service key header, so a userinfo component is
            // refused here exactly as it is refused for the forwarder URL: it can hide a
            // misconfigured proxy. The scheme and host checks above are unchanged.
            if (syncApiUri.userInfo != null) {
                throw IllegalStateException("$ENV_SYNC_API_URL must not carry userinfo (user:pass@)")
            }

            val syncApiServiceKey = readServiceKey(env)

            val maxRequestBodyBytes = readBounded(
                env, ENV_MAX_REQUEST_BODY, DEFAULT_MAX_REQUEST_BODY_BYTES,
                MIN_MAX_REQUEST_BODY_BYTES, MAX_MAX_REQUEST_BODY_BYTES,
            )
            val maxQueuedJobs = readBounded(
                env, ENV_MAX_QUEUED_JOBS, DEFAULT_MAX_QUEUED_JOBS,
                MIN_MAX_QUEUED_JOBS, MAX_MAX_QUEUED_JOBS,
            )
            val maxQueuedJobsPerAccount = readBounded(
                env, ENV_MAX_QUEUED_JOBS_PER_ACCOUNT, DEFAULT_MAX_QUEUED_JOBS_PER_ACCOUNT,
                MIN_MAX_QUEUED_JOBS, MAX_MAX_QUEUED_JOBS,
            )
            val forwardTimeoutSeconds = readBounded(
                env, ENV_FORWARD_TIMEOUT, DEFAULT_FORWARD_TIMEOUT_SECONDS,
                MIN_FORWARD_TIMEOUT_SECONDS, MAX_FORWARD_TIMEOUT_SECONDS,
            )

            return WhisperConfig(
                bindAddress,
                port,
                databasePath,
                forwarderUrl,
                resultTtlSeconds,
                agentRateLimitPerMin = agentRateLimitPerMin,
                userRateLimitPerMin = userRateLimitPerMin,
                syncApiBaseUrl = syncApiUrl,
                syncApiServiceKey = syncApiServiceKey,
                wordTimestamps = wordTimestamps,
                workers = workers,
                pollRateLimitPerMin = pollRateLimitPerMin,
                sealedRetentionSeconds = sealedRetentionSeconds,
                sealedRetrySeconds = sealedRetrySeconds,
                maxRequestBodyBytes = maxRequestBodyBytes,
                maxQueuedJobs = maxQueuedJobs,
                maxQueuedJobsPerAccount = maxQueuedJobsPerAccount,
                forwardTimeoutSeconds = forwardTimeoutSeconds,
                forwarderModel = readForwarderModel(env),
            )
        }

        /**
         * The model name. It is written as it is into the body of each upload, where a line break could forge another
         * part, so only printable ASCII is taken. The refusal leaves the value out: it may be a key set in the wrong line.
         */
        private fun readForwarderModel(env: Map<String, String>): String {
            val model = (env[ENV_FORWARDER_MODEL] ?: return DEFAULT_FORWARDER_MODEL).trim()
            if (model.length !in 1..MAX_FORWARDER_MODEL_LENGTH || model.any { it.code !in 0x20..0x7E }) {
                throw IllegalStateException(
                    "$ENV_FORWARDER_MODEL must be 1 to $MAX_FORWARDER_MODEL_LENGTH printable ASCII characters",
                )
            }
            return model
        }

        /** An optional whole number from [min] to [max]; absent means [default]. Any other value names [name]. */
        private fun readBounded(env: Map<String, String>, name: String, default: Int, min: Int, max: Int): Int {
            val raw = env[name] ?: return default
            val parsed = raw.trim().toIntOrNull()
                ?: throw IllegalStateException("$name is not a whole number: $raw")
            if (parsed !in min..max) {
                throw IllegalStateException("$name must be from $min to $max: $raw")
            }
            return parsed
        }
    }
}
