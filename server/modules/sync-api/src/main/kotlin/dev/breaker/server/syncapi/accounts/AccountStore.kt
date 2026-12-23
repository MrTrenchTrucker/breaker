package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.SqliteDatabase
import dev.breaker.server.syncapi.db.PendingSealedStoreClear
import dev.breaker.server.syncapi.settings.ServerSettingsStore
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.sql.Connection
import java.time.Clock
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

internal class AccountStore(
    internal val db: SqliteDatabase,
    private val hasher: VerifierHasher = VerifierHasher(),
    internal val clock: Clock = Clock.systemUTC(),
    internal val settings: ServerSettingsStore = ServerSettingsStore(db),
    internal val installCodeFile: String? = null,
) {
    internal val attempts = SigninAttemptStore(db, clock)

    // The not-found timing decoy: one fixed verifier, built once at startup with the hasher's
    // own iteration count. A missing account and a pending account both run one [hasher.matches]
    // against it before they answer, so each costs the same as a wrong verifier. It is never a
    // real account: no real verifier is derived from it, and a pending account's stored verifier
    // is never compared.
    private val timingDecoy: StoredVerifier =
        StoredVerifier(VerifierHasher.ALGO, hasher.iterations, ByteArray(VerifierHasher.SALT_BYTES), ByteArray(VerifierHasher.HASH_BYTES))

    private class AccountRow(val id: Long, val role: Role, val stored: StoredVerifier, val pending: Boolean)

    suspend fun register(
        username: String,
        salt: ByteArray,
        kdf: KdfParams,
        kdfVersion: Int,
        verifier: AuthVerifier,
    ): RegisterResult {
        if (!UsernameRules.isValid(username)) return RegisterResult.InvalidField("username")
        if (salt.size != CLIENT_SALT_BYTES) return RegisterResult.InvalidField("salt")
        if (kdfVersion != KdfBounds.REQUIRED_KDF_VERSION) return RegisterResult.InvalidField("kdf_version")
        if (!kdf.withinBounds()) return RegisterResult.KdfOutOfBounds

        // The hash takes hundreds of milliseconds. Running it before the transaction
        // keeps the single database lane free for other requests meanwhile. A name
        // that turns out to be taken costs one wasted hash; that is the price.
        val stored = withContext(Dispatchers.Default) { hasher.hashNew(verifier) }
        val saltCopy = salt.copyOf()
        val createdAtMs = clock.millis()
        return db.transaction<RegisterResult> { connection ->
            insertAccount(connection, username, saltCopy, kdf, kdfVersion, stored, createdAtMs)
        }
    }

    // Registers one account in ONE transaction, with the registration-closed rule
    // decided inside that same transaction on this connection: counts accounts on
    // this connection and reads the registration_open row on this connection (plain
    // SQL, no nested transaction, no ServerSettingsStore call inside). Zero accounts
    // -> always allowed (first account becomes admin). One or more accounts -> allowed
    // only when the switch is explicitly on, else Closed. The hash runs before the
    // transaction (as in register), but the route must not reach it when closed.
    suspend fun registerIfOpen(
        username: String,
        salt: ByteArray,
        kdf: KdfParams,
        kdfVersion: Int,
        verifier: AuthVerifier,
        installCode: String? = null,
    ): RegisterIfOpenResult {
        if (!UsernameRules.isValid(username)) return RegisterIfOpenResult.InvalidField("username")
        if (salt.size != CLIENT_SALT_BYTES) return RegisterIfOpenResult.InvalidField("salt")
        if (kdfVersion != KdfBounds.REQUIRED_KDF_VERSION) return RegisterIfOpenResult.InvalidField("kdf_version")
        if (!kdf.withinBounds()) return RegisterIfOpenResult.KdfOutOfBounds

        // Cheap pre-check before the slow hash: when zero accounts exist, the install
        // code must be present and match. A wrong code must not cost a full PBKDF2 hash.
        val zeroAccounts = installCodeFile != null && db.transaction<Long> { connection -> countAccounts(connection) } == 0L
        if (zeroAccounts) {
            val expected = readInstallCodeFile()
            if (expected == null || installCode == null ||
                !MessageDigest.isEqual(
                    installCode.toByteArray(Charsets.US_ASCII),
                    expected.toByteArray(Charsets.US_ASCII),
                )
            ) {
                return RegisterIfOpenResult.InstallCodeInvalid
            }
        }

        val stored = withContext(Dispatchers.Default) { hasher.hashNew(verifier) }
        val saltCopy = salt.copyOf()
        val createdAtMs = clock.millis()
        return db.transaction<RegisterIfOpenResult> { connection ->
            // Authoritative count and switch read, on this connection, inside the insert transaction.
            val accountCount = countAccounts(connection)
            val open = readRegistrationOpen(connection)
            if (accountCount >= 1 && !open) return@transaction RegisterIfOpenResult.Closed

            // Verify again inside the transaction (atomic with the insert).
            if (accountCount == 0L && installCodeFile != null) {
                val expected = readInstallCodeFile()
                if (expected == null || installCode == null ||
                    !MessageDigest.isEqual(
                        installCode.toByteArray(Charsets.US_ASCII),
                        expected.toByteArray(Charsets.US_ASCII),
                    )
                ) {
                    return@transaction RegisterIfOpenResult.InstallCodeInvalid
                }
            }

            val inserted = insertAccount(connection, username, saltCopy, kdf, kdfVersion, stored, createdAtMs)
            when (inserted) {
                is RegisterResult.Registered -> RegisterIfOpenResult.Registered(inserted.accountId, inserted.role)
                RegisterResult.UsernameTaken -> RegisterIfOpenResult.UsernameTaken
                RegisterResult.KdfOutOfBounds -> RegisterIfOpenResult.KdfOutOfBounds
                is RegisterResult.InvalidField -> RegisterIfOpenResult.InvalidField(inserted.field)
            }
        }
    }

    // Reads the install-code file (if configured) and returns its text, or null when
    // the file is absent, unreadable or malformed. Never throws.
    internal fun readInstallCodeFile(): String? {
        val path = installCodeFile ?: return null
        return try {
            InstallCode.read(Paths.get(path))
        } catch (_: IllegalStateException) {
            null
        }
    }

    // Deletes the install-code file best-effort after the first account has been committed.
    // A filesystem delete cannot roll back, so this runs outside the transaction: if it
    // fails the file stays and the next start simply ignores it (an account already exists,
    // so the code is moot - start must not fail).
    internal fun deleteInstallCodeFile() {
        val path = installCodeFile ?: return
        try {
            Files.deleteIfExists(Paths.get(path))
        } catch (_: IOException) {}
    }

    // Cheap read-only pre-check for the register route: true when an account already
    // exists and the switch is not explicitly on (absent reads closed), so the route can
    // answer 403 before the slow hash. The authoritative check is registerIfOpen's own.
    suspend fun registrationClosedNow(): Boolean {
        return db.transaction<Boolean> { connection ->
            countAccounts(connection) >= 1 && !readRegistrationOpen(connection)
        }
    }

    private fun countAccounts(connection: Connection): Long =
        connection.prepareStatement("SELECT count(*) FROM accounts").use { statement ->
            statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
        }

    // Public count used by the install-code path and any caller that needs it without
    // opening its own transaction.
    internal fun accountCount(): Long = runBlocking {
        db.transaction<Long> { connection -> countAccounts(connection) }
    }

    // Only a stored non-zero integer reads open; absent, 0 or any other type reads closed.
    private fun readRegistrationOpen(connection: Connection): Boolean =
        connection.prepareStatement(
            "SELECT int_value, typeof(int_value) FROM server_settings WHERE setting_key = ?",
        ).use { statement ->
            statement.setString(1, ServerSettingsStore.REGISTRATION_OPEN_KEY)
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.getString(2) == "integer" && rows.getLong(1) != 0L else false
            }
        }

    // No decoy for an unknown name: the answer for a missing account is a plain
    // NoSuchAccount, by design, and the caller decides what the outside world sees.
    suspend fun saltFor(username: String): SaltLookup {
        if (!UsernameRules.isValid(username)) return SaltLookup.NoSuchAccount
        val folded = UsernameRules.fold(username)
        return db.transaction<SaltLookup> { connection ->
            connection.prepareStatement(SELECT_PARAMS_SQL).use { statement ->
                statement.setString(1, folded)
                statement.executeQuery().use { rows ->
                    if (rows.next()) {
                        val kdf = KdfParams(rows.getInt(2), rows.getInt(3), rows.getInt(4))
                        SaltLookup.Found(rows.getBytes(1), kdf, rows.getInt(5))
                    } else {
                        SaltLookup.NoSuchAccount
                    }
                }
            }
        }
    }

    // Stores the first key set of an account. The UPDATE matches only a keyless row, so a second call
    // changes nothing, and key_version is only ever raised by one. An account that is waiting for a reset
    // is refused before the UPDATE. A SQL error is not caught here: the transaction rolls back and the
    // exception goes to the caller.
    suspend fun storeKeys(accountId: Long, keys: KeyBundle): StoreKeysResult {
        val dek = keys.wrappedDek
        val privkey = keys.wrappedBoxPrivkey
        val pubkey = keys.boxPubkey
        return db.transaction<StoreKeysResult> { connection ->
            if (pendingOn(connection, accountId) == true) return@transaction StoreKeysResult.ResetPending
            val changed = connection.prepareStatement(STORE_KEYS_SQL).use { statement ->
                statement.setBytes(1, dek)
                statement.setBytes(2, privkey)
                statement.setBytes(3, pubkey)
                statement.setLong(4, accountId)
                statement.executeUpdate()
            }
            if (changed == 1) {
                PendingSealedStoreClear.deleteAllOn(connection, accountId)
                connection.prepareStatement("SELECT key_version FROM accounts WHERE id = ?").use { statement ->
                    statement.setLong(1, accountId)
                    statement.executeQuery().use { rows ->
                        check(rows.next()) { "sync-api: the key version could not be read back" }
                        StoreKeysResult.Stored(rows.getInt(1))
                    }
                }
            } else {
                val exists = connection.prepareStatement("SELECT 1 FROM accounts WHERE id = ?").use { statement ->
                    statement.setLong(1, accountId)
                    statement.executeQuery().use { rows -> rows.next() }
                }
                if (exists) StoreKeysResult.AlreadyKeyed else StoreKeysResult.NoSuchAccount
            }
        }
    }

    // The stored key columns of one account, or null when no account has this id.
    suspend fun keysFor(accountId: Long): StoredKeys? =
        db.transaction<StoredKeys?> { connection -> keysOn(connection, accountId) }

    // The same read on the caller's connection, so a caller can run it inside its own transaction.
    internal fun keysOn(connection: Connection, accountId: Long): StoredKeys? =
        connection.prepareStatement(SELECT_KEYS_SQL).use { statement ->
            statement.setLong(1, accountId)
            statement.executeQuery().use { rows ->
                if (rows.next()) {
                    val keyVersion = rows.getInt(4)
                    val rekeyedAt = rows.getLong(6)
                    val rekeyedAtMs: Long? = if (rows.wasNull()) null else rekeyedAt
                    val resetAt = rows.getLong(7)
                    val resetAtMs: Long? = if (rows.wasNull()) null else resetAt
                    StoredKeys(
                        rows.getBytes(1),
                        rows.getBytes(2),
                        rows.getBytes(3),
                        keyVersion,
                        rows.getBytes(5),
                        rekeyedAtMs,
                        resetAtMs,
                    )
                } else {
                    null
                }
            }
        }

    // Whether the account is waiting for a reset to be completed, or null when no account has this id.
    suspend fun resetPendingOf(accountId: Long): Boolean? =
        db.transaction<Boolean?> { connection -> pendingOn(connection, accountId) }

    private fun pendingOn(connection: Connection, accountId: Long): Boolean? =
        connection.prepareStatement(SELECT_PENDING_SQL).use { statement ->
            statement.setLong(1, accountId)
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.getInt(1) == 1 else null
            }
        }

    // The folded name of one account, or null when no account has this id. The password change uses it
    // to find the wrong-password row it clears.
    suspend fun foldedNameOf(accountId: Long): String? =
        db.transaction<String?> { connection ->
            connection.prepareStatement(SELECT_FOLDED_NAME_SQL).use { statement ->
                statement.setLong(1, accountId)
                statement.executeQuery().use { rows ->
                    if (rows.next()) rows.getString(1) else null
                }
            }
        }

    /**
     * The ids of all accounts, in id order (insertion order). Used by the clear-store route to
     * apply the clear to every account, one transaction per account.
     */
    suspend fun accountIds(): List<Long> =
        db.transaction<List<Long>> { connection ->
            connection.prepareStatement(SELECT_ALL_ACCOUNT_IDS_SQL).use { statement ->
                statement.executeQuery().use { rows ->
                    val result = ArrayList<Long>()
                    while (rows.next()) result.add(rows.getLong(1))
                    result
                }
            }
        }

    /**
     * The accounts ordered by username_lower, capped at [limit], with a truncated flag that is
     * true when more rows exist than the cap. The cap plus one is read so truncation is
     * detected in the same statement. Only username and role are selected, so
     * no verifier hash, salt or wrapped key material leaves this method.
     */
    suspend fun listAccounts(limit: Int): AccountList =
        db.transaction<AccountList> { connection ->
            connection.prepareStatement(LIST_ACCOUNTS_SQL).use { statement ->
                statement.setInt(1, limit + 1)
                statement.executeQuery().use { rows ->
                    val all = ArrayList<AccountSummary>()
                    while (rows.next()) {
                        all.add(AccountSummary(rows.getString(1), Role.fromDb(rows.getString(2))))
                    }
                    val truncated = all.size > limit
                    val page = if (truncated) all.subList(0, limit) else all
                    AccountList(page, truncated)
                }
            }
        }

    /**
     * The id of the account with this folded name, or null when no account has this name.
     * Used by the clear-store route to look up a named account.
     */
    suspend fun accountIdOfFolded(folded: String): Long? =
        db.transaction<Long?> { connection ->
            connection.prepareStatement(SELECT_ACCOUNT_ID_OF_FOLDED_SQL).use { statement ->
                statement.setString(1, folded)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else null }
            }
        }

    /**
     * True when an account other than [accountId] has the admin role and is not waiting for a reset.
     * It runs on the caller's connection, inside the caller's transaction, and writes nothing. The
     * admin reset uses it to keep one usable admin. The demotion counts the same rule in DEMOTE_SQL.
     */
    internal fun anotherUsableAdminOn(connection: Connection, accountId: Long): Boolean =
        connection.prepareStatement(SELECT_ANOTHER_USABLE_ADMIN_SQL).use { statement ->
            statement.setLong(1, accountId)
            statement.executeQuery().use { rows -> rows.next() && rows.getInt(1) == 1 }
        }

    // The same hashing as register, off the database lane, so a caller can hash before it opens its
    // own transaction.
    suspend fun hashVerifier(verifier: AuthVerifier): StoredVerifier =
        withContext(Dispatchers.Default) { hasher.hashNew(verifier) }

    // Runs a counting write inside try/catch: CancellationException is rethrown, any other exception
    // is swallowed so a failed counting write never changes a login answer (fail open).
    private suspend fun guardCounting(block: suspend () -> Unit) {
        try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
        }
    }

    suspend fun verify(username: String, verifier: AuthVerifier, addressKey: String? = null): VerifyResult {
        if (!UsernameRules.isValid(username)) return VerifyResult.Rejected
        val folded = UsernameRules.fold(username)

        // The admin switch is read live on every call: after the malformed-username
        // return and before the lock check. A failed read counts as ON (the default).
        val limitOn = try {
            settings.wrongPwLimitEnabled()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            true
        }
        if (!limitOn) {
            // Switch OFF: no lock read, no count, no clear. Read the row. A missing or pending
            // name runs the decoy hash and is Rejected; an active name is hashed and answered.
            val row = db.transaction<AccountRow?> { connection -> readAccountRow(connection, folded) }
            if (row == null || row.pending) {
                // Not-found and pending cost one full hash, the same as a wrong verifier: the decoy
                // runs outside the (now ended) transaction, on the default lane.
                withContext(Dispatchers.Default) { hasher.matches(verifier, timingDecoy) }
                return VerifyResult.Rejected
            }
            val matches = withContext(Dispatchers.Default) { hasher.matches(verifier, row.stored) }
            if (!matches) return VerifyResult.Rejected
            return VerifyResult.Verified(row.id, row.role)
        }

        // Switch ON: the lock, count and clear path, unchanged.
        val until = try {
            attempts.lockedUntil(folded, addressKey)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            0L
        }
        if (until > 0L) {
            return VerifyResult.Locked
        }

        val row = db.transaction<AccountRow?> { connection -> readAccountRow(connection, folded) }
        // A pending name takes the same path as an unknown name: one decoy hash, then a counted try.
        if (row == null || row.pending) {
            // Same decoy as the switch-off path: a missing or pending name costs one full hash.
            withContext(Dispatchers.Default) { hasher.matches(verifier, timingDecoy) }
            guardCounting { attempts.recordWrong(folded, addressKey) }
            return VerifyResult.Rejected
        }
        // The transaction has ended: the slow hash must not hold the database lane.
        val matches = withContext(Dispatchers.Default) { hasher.matches(verifier, row.stored) }
        if (!matches) {
            guardCounting { attempts.recordWrong(folded, addressKey) }
            return VerifyResult.Rejected
        }
        guardCounting { attempts.clearRight(folded, addressKey) }
        return VerifyResult.Verified(row.id, row.role)
    }

    /** Delegates to the attempt store: the locked_until_ms for [folded], else 0L. */
    suspend fun lockedUntil(folded: String, addressKey: String? = null): Long = attempts.lockedUntil(folded, addressKey)

    private fun insertAccount(
        connection: Connection,
        username: String,
        salt: ByteArray,
        kdf: KdfParams,
        kdfVersion: Int,
        stored: StoredVerifier,
        createdAtMs: Long,
    ): RegisterResult {
        val folded = UsernameRules.fold(username)
        val taken = connection.prepareStatement("SELECT 1 FROM accounts WHERE username_lower = ?").use { statement ->
            statement.setString(1, folded)
            statement.executeQuery().use { rows -> rows.next() }
        }
        if (taken) return RegisterResult.UsernameTaken

        connection.prepareStatement(INSERT_SQL).use { statement ->
            statement.setString(1, username)
            statement.setString(2, folded)
            statement.setBytes(3, salt)
            statement.setInt(4, kdf.memoryKib)
            statement.setInt(5, kdf.iterations)
            statement.setInt(6, kdf.parallelism)
            statement.setInt(7, kdfVersion)
            statement.setString(8, stored.algo)
            statement.setInt(9, stored.iterations)
            statement.setBytes(10, stored.salt)
            statement.setBytes(11, stored.hash)
            statement.setLong(12, createdAtMs)
            statement.executeUpdate()
        }
        // A row left over for this name (wrong tries made before the account existed) is dropped
        // in the same transaction, so a new account never starts locked.
        connection.prepareStatement(DROP_ATTEMPTS_SQL).use { statement ->
            statement.setString(1, folded)
            statement.executeUpdate()
        }
        return connection.createStatement().use { statement ->
            statement.executeQuery("SELECT id, role FROM accounts WHERE id = last_insert_rowid()").use { rows ->
                check(rows.next()) { "sync-api: the new account row could not be read back" }
                RegisterResult.Registered(rows.getLong(1), Role.fromDb(rows.getString(2)))
            }
        }
    }

    /**
     * Deletes the wrong-password rows of [username], in a transaction of its own, for a caller that
     * has none. The admin reset, the completion of a reset and the password change clear the rows
     * inside their own transaction through [SigninAttemptStore.clearOn]. A malformed name touches nothing. A database error is not swallowed,
     * so a reset never pretends it worked. It touches no token: a signed-in session is not affected.
     */
    suspend fun clearAttempts(username: String) {
        if (!UsernameRules.isValid(username)) return
        attempts.clear(UsernameRules.fold(username))
    }

    /**
     * Sets the admin role of the account with this folded name, in ONE transaction. A promotion
     * always succeeds. A demotion succeeds only while another usable admin remains, meaning an
     * admin that is not waiting for a reset: the UPDATE itself carries that count, so the check and
     * the write are one atomic unit under the write lock the enclosing transaction holds. An account
     * that has the asked role is answered as updated (idempotent) and not written. The stored
     * username (as registered) is returned.
     */
    suspend fun setAdminRole(folded: String, admin: Boolean): UpdateRoleResult =
        db.transaction<UpdateRoleResult> { connection ->
            val current = connection.prepareStatement(SELECT_NAME_AND_ROLE_SQL).use { statement ->
                statement.setString(1, folded)
                statement.executeQuery().use { rows ->
                    if (rows.next()) Pair(rows.getString(1), Role.fromDb(rows.getString(2))) else null
                }
            }
            if (current == null) {
                UpdateRoleResult.NoSuchAccount
            } else {
                val target = if (admin) Role.ADMIN else Role.USER
                if (current.second == target) {
                    UpdateRoleResult.Updated(current.first, target)
                } else {
                    val changed = connection.prepareStatement(if (admin) PROMOTE_SQL else DEMOTE_SQL).use { statement ->
                        statement.setString(1, folded)
                        statement.executeUpdate()
                    }
                    if (changed == 1) {
                        UpdateRoleResult.Updated(current.first, target)
                    } else {
                        // The role is read in this same transaction, so only the count of other usable admins can stop a demotion.
                        check(!admin) { "sync-api: the role promotion changed no row" }
                        UpdateRoleResult.LastAdmin
                    }
                }
            }
        }

    private fun readAccountRow(connection: Connection, folded: String): AccountRow? =
        connection.prepareStatement(SELECT_VERIFIER_SQL).use { statement ->
            statement.setString(1, folded)
            statement.executeQuery().use { rows ->
                if (rows.next()) {
                    val stored = StoredVerifier(rows.getString(3), rows.getInt(4), rows.getBytes(5), rows.getBytes(6))
                    AccountRow(rows.getLong(1), Role.fromDb(rows.getString(2)), stored, rows.getInt(7) == 1)
                } else {
                    null
                }
            }
        }

    private companion object {
        // The client salt is the schema's 16-byte column, unrelated to the hasher's own salt.
        const val CLIENT_SALT_BYTES = 16

        const val SELECT_PARAMS_SQL =
            "SELECT salt, kdf_memory_kib, kdf_iterations, kdf_parallelism, kdf_version " +
                "FROM accounts WHERE username_lower = ?"

        const val STORE_KEYS_SQL =
            "UPDATE accounts SET wrapped_dek = ?, wrapped_box_privkey = ?, box_pubkey = ?, " +
                "key_version = key_version + 1 WHERE id = ? AND wrapped_dek IS NULL"

        const val SELECT_KEYS_SQL =
            "SELECT wrapped_dek, wrapped_box_privkey, box_pubkey, key_version, prev_wrapped_dek, " +
                "rekeyed_at, reset_at FROM accounts WHERE id = ?"

        const val SELECT_PENDING_SQL = "SELECT reset_pending FROM accounts WHERE id = ?"

        const val SELECT_FOLDED_NAME_SQL = "SELECT username_lower FROM accounts WHERE id = ?"

        const val DROP_ATTEMPTS_SQL = "DELETE FROM signin_attempts WHERE username_lower = ?"

        const val SELECT_VERIFIER_SQL =
            "SELECT id, role, verifier_algo, verifier_iters, verifier_salt, verifier_hash, reset_pending " +
                "FROM accounts WHERE username_lower = ?"

        const val SELECT_NAME_AND_ROLE_SQL = "SELECT username, role FROM accounts WHERE username_lower = ?"

        const val PROMOTE_SQL = "UPDATE accounts SET role = 'admin' WHERE username_lower = ? AND role = 'user'"

        // The last usable admin stays: another usable admin is looked for inside the statement, not read in a
        // separate step. A usable admin is an admin that is not waiting for a reset.
        const val DEMOTE_SQL =
            "UPDATE accounts SET role = 'user' WHERE username_lower = ? AND role = 'admin' " +
                "AND EXISTS (SELECT 1 FROM accounts other WHERE other.role = 'admin' AND other.reset_pending = 0 " +
                "AND other.id <> accounts.id)"

        const val SELECT_ANOTHER_USABLE_ADMIN_SQL =
            "SELECT EXISTS (SELECT 1 FROM accounts WHERE role = 'admin' AND reset_pending = 0 AND id <> ?)"

        const val SELECT_ALL_ACCOUNT_IDS_SQL = "SELECT id FROM accounts ORDER BY id"

        // Only the two public columns: the verifier hash, salt and wrapped key material are
        // never selected here, so they cannot leak through the admin users listing.
        const val LIST_ACCOUNTS_SQL =
            "SELECT username, role FROM accounts ORDER BY username_lower LIMIT ?"

        const val SELECT_ACCOUNT_ID_OF_FOLDED_SQL = "SELECT id FROM accounts WHERE username_lower = ?"

        // The role is decided inside this one statement: the first account ever
        // stored becomes the admin. A count read in a separate step could be stale
        // by the time the row is written; here the count and the insert are one
        // atomic unit under the write lock the enclosing transaction already holds.
        const val INSERT_SQL =
            "INSERT INTO accounts (username, username_lower, role, salt, kdf_memory_kib, kdf_iterations, " +
                "kdf_parallelism, kdf_version, verifier_algo, verifier_iters, verifier_salt, verifier_hash, " +
                "created_at_ms) VALUES (?, ?, " +
                "CASE WHEN (SELECT COUNT(*) FROM accounts) = 0 THEN 'admin' ELSE 'user' END, " +
                "?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    }
}

/** One account's public listing fields: no secret columns. */
internal data class AccountSummary(val username: String, val role: Role)

/** A page of accounts plus whether the table held more than the page. */
internal data class AccountList(val users: List<AccountSummary>, val truncated: Boolean)
