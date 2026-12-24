package dev.breaker.shared.api

/**
 * A request to delete an account and everything it holds on the server.
 *
 * Mirrors the `DeleteAccountRequest` schema in the OpenAPI spec. The server
 * refuses the call unless confirm equals username character by character.
 */
data class DeleteAccountRequest(
    val username: String,
    val confirm: String,
)
