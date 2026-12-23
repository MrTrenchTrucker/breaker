package dev.breaker.server.syncapi.tokens

/**
 * One row of the device list: a live session's id, stored name, last-seen time and creation time,
 * the last two in milliseconds. The creation time is the token row's created_at_ms.
 */
internal data class DeviceSession(
    val id: Long,
    val name: String?,
    val lastSeenMs: Long,
    val createdAtMs: Long,
)
