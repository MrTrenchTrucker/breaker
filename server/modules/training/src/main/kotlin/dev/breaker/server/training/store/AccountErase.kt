package dev.breaker.server.training.store

/** A sample upload, a sample delete or a job start for an account that is gone for good: refused. */
internal class AccountGone : RuntimeException()

/** Only inside a transaction of the store: the write and the erase that names the account never overlap. */
internal fun TrainingStore.refuseGone(accountId: Long) {
    if (accountId in goneAccounts) throw AccountGone()
}

/**
 * Erases the samples, the model and every job row of the account in one transaction. Without [gone] the
 * accounts row stays and its generation moves on by one; an id never seen gets none. With [gone] the row is
 * deleted too, and the id goes into the set of [TrainingStore.goneAccounts], so that a late write is
 * refused. Answers the ids of the erased jobs, for their work folders.
 */
internal suspend fun TrainingStore.eraseRows(accountId: Long, gone: Boolean): List<String> = db.transaction { c ->
    val jobIds = c.prepareStatement("SELECT job_id FROM jobs WHERE account_id = ?").use { s ->
        s.setLong(1, accountId)
        s.executeQuery().use { r ->
            val out = ArrayList<String>()
            while (r.next()) out.add(r.getString(1))
            out
        }
    }
    for (sql in listOf(
        "DELETE FROM samples WHERE account_id = ?",
        "DELETE FROM models WHERE account_id = ?",
        "DELETE FROM jobs WHERE account_id = ?",
        if (gone) {
            "DELETE FROM accounts WHERE account_id = ?"
        } else {
            "UPDATE accounts SET generation = generation + 1 WHERE account_id = ?"
        },
    )) {
        c.prepareStatement(sql).use { s ->
            s.setLong(1, accountId)
            s.executeUpdate()
        }
    }
    if (gone) goneAccounts.add(accountId)
    jobIds
}
