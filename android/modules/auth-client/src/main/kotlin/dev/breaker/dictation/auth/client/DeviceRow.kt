package dev.breaker.dictation.auth.client

/**
 * One row of the device list answer: id, name, last-seen ms, current flag, and the created ms when the
 * row's created_at member is a time in the feed form (null otherwise).
 */
data class DeviceRow(
    val id: Long,
    val name: String?,
    val lastSeenMs: Long,
    val current: Boolean,
    val createdAtMs: Long? = null,
)
