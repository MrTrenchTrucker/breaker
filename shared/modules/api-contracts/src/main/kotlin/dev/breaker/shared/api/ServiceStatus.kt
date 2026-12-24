package dev.breaker.shared.api

/** The body of `GET /v1/status`: a list of services, each named and up/down, a down one with at most one reason word. */
data class ServiceStatusReply(
    val services: List<ServiceStatus>,
)

/**
 * One service: its name, whether it is up, and why not.
 *
 * `reason` is set only when `up` is false. It is one fixed word: `not_reachable`,
 * `key_refused`, `switched_off` or `setting_unknown`. No address, key or error text
 * belongs here, because every signed-in user reads it.
 */
data class ServiceStatus(
    val name: String,
    val up: Boolean,
    val reason: String? = null,
)
