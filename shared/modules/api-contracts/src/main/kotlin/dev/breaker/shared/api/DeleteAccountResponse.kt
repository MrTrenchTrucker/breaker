package dev.breaker.shared.api

/**
 * How far the delete of an account got.
 *
 * Mirrors the `DeleteAccountResponse` schema in the OpenAPI spec. `status` is
 * `deleted` when everything is done, and `finishing` while the server still
 * asks its other parts.
 */
data class DeleteAccountResponse(
    val status: String,
) {
    init {
        require(status == "deleted" || status == "finishing") {
            "status must be deleted or finishing"
        }
    }
}
