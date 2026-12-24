package dev.breaker.shared.api

/**
 * The connectivity probe result for the configured transcription service.
 *
 * Mirrors the `TestServiceResult` schema in the OpenAPI spec. `state` names the
 * cause when `reachable` is false and the cause is `key_refused`, `switched_off` or
 * `setting_unknown`.
 */
data class TestServiceResult(
    val reachable: Boolean,
    val state: String? = null,
)
