package dev.breaker.shared.api

/**
 * What a visitor may do before any sign-in: whether the server waits for its
 * first account, and whether the admin has opened registration.
 *
 * Mirrors the `SetupState` schema in the OpenAPI spec.
 */
data class SetupState(
    val needsFirstAccount: Boolean,
    val registrationOpen: Boolean,
)
