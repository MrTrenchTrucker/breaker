package dev.breaker.shared.api

/**
 * A request to clear the wrong-password counts of one account name.
 *
 * Mirrors the `AdminUnlockAccountRequest` schema in the OpenAPI spec.
 */
data class AdminUnlockAccountRequest(
    val username: String,
)
