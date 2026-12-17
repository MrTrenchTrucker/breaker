package dev.breaker.server.syncapi

import java.util.logging.Logger

private val logger: Logger = Logger.getLogger("dev.breaker.server.syncapi.adminunlock")

// The one line a successful admin unlock writes: the admin's name and the account name, never a token,
// a count or an address.
internal fun logAdminUnlock(adminName: String, username: String) {
    logger.info("sync-api: admin $adminName unlocked $username")
}
