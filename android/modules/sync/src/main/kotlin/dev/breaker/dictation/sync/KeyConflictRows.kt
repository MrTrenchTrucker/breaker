package dev.breaker.dictation.sync

/**
 * The saves parked for a key conflict: a push the server refused with a 409 because it is sealed at
 * another key version than the account's. The text of such a row is fine, so it can be sent once the
 * phone holds a newer key version. The parked reason carries the version of the refused push; the
 * bare word stands for a row whose version is not known.
 */

/** The error word of a 409, and the whole reason of a row parked without a version. */
private const val KEY_CONFLICT = "conflict"

private const val KEY_CONFLICT_AT = "$KEY_CONFLICT at key version "

/**
 * The reason to park a push refused with a 409 and the error [word], sealed at [keyVersion]. A word
 * other than the one for a key conflict is kept as it is, so that row is not taken for one.
 */
internal fun keyConflictReason(word: String, keyVersion: Int): String =
    if (word == KEY_CONFLICT) KEY_CONFLICT_AT + keyVersion else word

/** The key version in a key-conflict [reason], 0 for the bare word, or null for any other reason or none. */
private fun keyConflictVersion(reason: String?): Int? {
    if (reason == null) return null
    if (reason == KEY_CONFLICT) return 0
    val version = reason.removePrefix(KEY_CONFLICT_AT).toIntOrNull() ?: return null
    return if (version >= 1 && reason == KEY_CONFLICT_AT + version) version else null
}

/**
 * Puts every save parked for a key conflict below the port's key version back in the queue, in one
 * transaction, and returns how many. Each row keeps its place, id and text. A row refused at the
 * port's own version stays parked, so a row goes back once per newer key version and a repeated call
 * changes nothing. With no port, or a port without keys, it returns 0 and writes nothing.
 */
fun QueuedSyncService.requeueKeyConflicts(): Int {
    val version = currentKeyVersion()
    if (version < 1) return 0
    return database.transaction {
        database.saveRows().count { row ->
            val refusedAt = keyConflictVersion(row.parkedReason)
            refusedAt != null && refusedAt < version && database.unparkRow(row.clientId)
        }
    }
}

/**
 * [requeueKeyConflicts] at the start of a drain. It covers a take the step after a sign-in did not put back: the
 * process ended before that step, or the refusal came after it. The port is asked only when such a row is parked.
 */
internal fun QueuedSyncService.requeueAtDrain() {
    if (conflictTakes() > 0) requeueKeyConflicts()
}

/**
 * How many takes are not on the server and can be sent: the live saves and the saves parked for a
 * key conflict. Deletes and rows refused for good are left out.
 */
fun QueuedSyncService.waitingTakes(): Int =
    database.saveRows().count { it.parkedReason == null || keyConflictVersion(it.parkedReason) != null }

/** How many saves are parked for a key conflict. */
fun QueuedSyncService.conflictTakes(): Int =
    database.saveRows().count { keyConflictVersion(it.parkedReason) != null }
