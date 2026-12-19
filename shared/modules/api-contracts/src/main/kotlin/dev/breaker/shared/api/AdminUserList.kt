package dev.breaker.shared.api

/**
 * A page of the admin user listing, mirroring the `AdminUserList` schema in the
 * OpenAPI spec for `GET /v1/admin/users`.
 *
 * `users` holds at most the first 500 accounts ordered by username_lower and
 * `truncated` is true when the table held more.
 */
data class AdminUserList(
    val users: List<AdminUser>,
    val truncated: Boolean,
)
