package dev.breaker.shared.api

/**
 * One account in the admin user listing, mirroring the `AdminUser` schema in the
 * OpenAPI spec for `GET /v1/admin/users`.
 *
 * Only the public listing fields are present: username and role. No verifier hash,
 * salt, wrapped key material or token is part of this type or the endpoint.
 */
data class AdminUser(
    val username: String,
    val role: AdminUserRole,
)
