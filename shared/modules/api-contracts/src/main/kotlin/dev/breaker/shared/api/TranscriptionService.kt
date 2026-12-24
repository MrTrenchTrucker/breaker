package dev.breaker.shared.api

/**
 * The configured transcription service as read by the admin.
 *
 * Mirrors the `TranscriptionService` schema in the OpenAPI spec. The API key is
 * never echoed; `apiKeySet` reports whether one has been stored. `inUse` is set
 * only as false: the service is saved but whisper-server does not use it until it
 * is saved once more.
 */
data class TranscriptionService(
    val name: String,
    val baseUrl: String,
    val apiKeySet: Boolean,
    val enabled: Boolean,
    val inUse: Boolean? = null,
)
