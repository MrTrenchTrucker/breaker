package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.PreviousKeyState
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.KdfParams
import dev.breaker.dictation.core.model.KdfRefusal
import dev.breaker.dictation.core.model.KdfRefused
import dev.breaker.dictation.core.model.KeyEncryptionKey
import dev.breaker.dictation.core.port.KeyDerivation
import dev.breaker.shared.api.LoginResponse
import dev.breaker.shared.api.RegisterRequest
import dev.breaker.shared.api.SaltRequest
import dev.breaker.shared.api.SaltResponse
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.CryptoRefused
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import java.io.IOException
import java.util.Base64

internal class ServerAuthServiceOps(
    private val baseUrl: () -> String,
    private val http: AuthHttp,
    private val keyDerivation: KeyDerivation,
    private val vault: SessionVault,
    private val saltSource: () -> ByteArray,
    private val jsonHeaders: List<Pair<String, String>>,
    private val registerParams: KdfParams,
    private val keyPorts: AccountKeyPorts? = null,
    private val serverAddresses: () -> List<String> = { listOf(baseUrl()) },
    private val guard: AccountChangeGuard? = null,
    private val deviceName: () -> String? = { null },
) {

    /**
     * What the last settled login's reply said about the previous data key.
     *
     * The state is reported here rather than raised: a warning raised as a failure would make a
     * recoverable defect look like an authentication problem, and the file cannot record it (FORMAT
     * 2 has no byte for a state and a fresh read sees only an absent slot), so the caller reads the
     * state from the login it just performed instead of from the store. It is never an
     * [AuthFailureReason], and it is written once per login, not once per read.
     */
    var lastPreviousKey: PreviousKeyState = PreviousKeyState.COMPLETE
        private set

    /**
     * What the last login's reply named about the account notices: the reset and key-change
     * dates as epoch milliseconds, or null for a date the device cannot read. Reported, never raised.
     */
    var lastAccountNotices: AccountNotices = AccountNotices.NONE
        private set

    /**
     * Records what the reply named about the previous data key. UNREADABLE is set for exactly that
     * login: nothing is stored from the broken wrap, nothing already stored is destroyed and the
     * login completes, so there is a state to report and no failure to raise. COMPLETE and STORED
     * clear it, so the field always describes the login that just ran.
     */
    private fun reportPreviousKey(state: PreviousKeyState) {
        lastPreviousKey = state
    }

    internal fun doRegister(username: String, password: CharArray): AuthSession =
        doRegister(username, password, null)

    internal fun doRegister(username: String, password: CharArray, installCode: String?): AuthSession {
        val base = baseUrl()
        val registerUrl = resolve(base, AccountRules.REGISTER_PATH)
        val sender = LoginSender(resolve(base, AccountRules.LOGIN_PATH), deviceName, this::jsonPost)
        requireUsername(username)
        if (!AccountRules.isLongEnough(password)) throw AuthFailure(AuthFailureReason.WEAK_PASSWORD)
        val salt = saltSource()
        if (salt.size != AccountRules.SALT_BYTES) throw KdfRefused(KdfRefusal.BAD_SALT_LENGTH)
        val session = try {
            withDerived(password, salt, registerParams) { verifier, kek ->
                postRegister(registerUrl, username, salt, verifier, installCode)
                settleKeys(base, username, verifier, kek, salt, sender.login(username, verifier), sender)
            }
        } catch (settleFailure: Exception) {
            if (guard != null && guard.beforeStoreEntered) {
                try {
                    guard.abandon()
                } catch (abandonFailure: Exception) {
                    // the original failure is what propagates; abandon must not mask it
                }
            }
            throw settleFailure
        }
        try {
            revokePrevious()
            storeSession(base, session)
        } catch (storeFailure: Exception) {
            if (guard != null && guard.beforeStoreEntered) {
                try {
                    guard.abandon()
                } catch (abandonFailure: Exception) {
                    // the original failure is what propagates; abandon must not mask it
                }
            }
            throw storeFailure
        }
        try {
            guard?.commit()
        } catch (commitFailure: Exception) {
            // A failed commit must not undo a stored sign-in: the marker stays set and the
            // start-up finish heals it (owner := the stored Known session id).
        }
        return session
    }

    internal fun doLogin(username: String, password: CharArray): AuthSession {
        val base = baseUrl()
        val sender = LoginSender(resolve(base, AccountRules.LOGIN_PATH), deviceName, this::jsonPost)
        val saltUrl = resolve(base, AccountRules.SALT_PATH)
        requireUsername(username)
        val reply = postSalt(saltUrl, username)
        val salt = Base64.getDecoder().decode(reply.salt)
        val params = KdfParams(
            reply.kdfParams.memoryKib,
            reply.kdfParams.iterations,
            reply.kdfParams.parallelism,
            AccountRules.OUTPUT_LENGTH,
            reply.kdfVersion,
        )
        val session = try {
            withDerived(password, salt, params) { verifier, kek ->
                settleKeys(base, username, verifier, kek, salt, sender.login(username, verifier), sender)
            }
        } catch (settleFailure: Exception) {
            if (guard != null && guard.beforeStoreEntered) {
                try {
                    guard.abandon()
                } catch (abandonFailure: Exception) {
                    // the original failure is what propagates; abandon must not mask it
                }
            }
            throw settleFailure
        }
        try {
            revokePrevious()
            storeSession(base, session)
        } catch (storeFailure: Exception) {
            if (guard != null && guard.beforeStoreEntered) {
                try {
                    guard.abandon()
                } catch (abandonFailure: Exception) {
                    // the original failure is what propagates; abandon must not mask it
                }
            }
            throw storeFailure
        }
        try {
            guard?.commit()
        } catch (commitFailure: Exception) {
            // A failed commit must not undo a stored sign-in: the marker stays set and the
            // start-up finish heals it (owner := the stored Known session id).
        }
        return session
    }

    internal fun doLogout() {
        val stored = readThenClear()
        val base = baseUrl()
        val record = stored?.let { SessionRecord.decode(it) } ?: return
        if (!ServerAddressMatch.oneOf(record.server, serverAddresses())) return
        val url = AccountRules.endpoint(base, AccountRules.LOGOUT_PATH) ?: return
        bestEffortLogout(url, record.session.token)
    }

    /**
     * The device list read. The record is loaded and the address is read once, inside the lock;
     * the request is sent only when a readable record exists and the stored address is one of the
     * configured server addresses. Nothing is stored and the vault is never cleared.
     */
    internal fun doDevices(): List<DeviceRow>? {
        val stored = loadOrNull() ?: return null
        val record = SessionRecord.decode(stored) ?: return null
        val base = baseUrl()
        if (!ServerAddressMatch.oneOf(record.server, serverAddresses())) return null
        val url = AccountRules.endpoint(base, AccountRules.DEVICES_PATH) ?: return null
        val reply = bearerGet(url, record.session.token)
        return ServerAuthReplies.devices(reply)
    }

    /** The stored record text, or null when the vault is empty or cannot be read. */
    internal fun loadOrNull(): String? =
        try {
            vault.load()
        } catch (unreadable: Exception) {
            null
        }

    internal fun doHasUnfinishedRekey(): Boolean {
        val ports = keyPorts ?: return false
        val held = ports.credentials.readKeys() ?: return false
        return try {
            held.hasPreviousDek
        } finally {
            held.wipe()
        }
    }

    internal fun doFinishUnfinishedRekey(): RekeyFinish {
        val ports = keyPorts ?: return RekeyFinish.NOT_HELD
        val held = ports.credentials.readKeys() ?: return RekeyFinish.NOT_HELD
        return try {
            AccountKeyFlow(ports, guard).finishHeld(held, ports.pendingRecords)
        } finally {
            held.wipe()
        }
    }

    /**
     * Revokes, best effort, the session the vault already holds. The request goes to that record's
     * own server with that record's own bearer, never to the address read now. A missing, unreadable
     * or undecodable record, or a record whose server gives no endpoint, sends nothing.
     */
    private fun revokePrevious() {
        val record = loadOrNull()?.let { SessionRecord.decode(it) } ?: return
        val url = AccountRules.endpoint(record.server, AccountRules.LOGOUT_PATH) ?: return
        bestEffortLogout(url, record.session.token)
    }

    /** Reads the stored record, then clears the vault. A failing read still clears, and sends nothing. */
    private fun readThenClear(): String? {
        val loaded = try {
            vault.load()
        } catch (loadFailure: Exception) {
            try {
                vault.clear()
            } catch (clearFailure: Exception) {
                loadFailure.addSuppressed(clearFailure)
            }
            throw loadFailure
        }
        vault.clear()
        return loaded
    }

    /**
     * Derives the keys once, runs [block] with the base64 text of the verifier and the key-encryption
     * key of that same derivation, then wipes both. The key-encryption key must not be kept by [block].
     */
    private fun <T> withDerived(
        password: CharArray,
        salt: ByteArray,
        params: KdfParams,
        block: (String, KeyEncryptionKey) -> T,
    ): T {
        val keys = keyDerivation.deriveKeys(password, salt, params)
        return try {
            val raw = keys.authVerifier.copyBytes()
            try {
                block(Base64.getEncoder().encodeToString(raw), keys.kek)
            } finally {
                raw.fill(0)
            }
        } finally {
            keys.wipe()
        }
    }

    /**
     * Sets up or opens the account keys inside the derivation that made [kek], then returns the
     * session. With no key ports it is only the session check, as before. With them the session is
     * validated first, the key step runs, and any failure after the server issued a token sends one
     * best-effort logout of the newest token and stores nothing here.
     */
    private fun settleKeys(
        base: String,
        username: String,
        verifier: String,
        kek: KeyEncryptionKey,
        salt: ByteArray,
        first: LoginResponse,
        sender: LoginSender,
    ): AuthSession {
        // The notices are reported from the login reply on every path, including the no-ports
        // early return, so the app always sees the dates the server named for this login.
        lastAccountNotices = AccountNotices.of(first)
        val ports = keyPorts ?: return ServerAuthReplies.session(username, first)
        val session = ServerAuthReplies.session(username, first)
        var current = first.token
        try {
            val settled = AccountKeyFlow(ports, guard, first.accountId, { readPreviousIdentity(vault) }).settle(
                kek,
                salt,
                first,
                upload = { bearer, body -> bearerKeysPost(base, bearer, body) },
                relogin = { sender.login(username, verifier).also { current = it.token } },
                dropToken = { token -> bestEffortLogout(resolve(base, AccountRules.LOGOUT_PATH), token) },
            )
            // The previous-key state is named and returned, so a broken previous wrap is reported
            // to the caller rather than being read off the file, which cannot record it.
            val reply = settled.reply
            reportPreviousKey(settled.previousKey)
            return if (reply === first) session else ServerAuthReplies.session(username, reply)
        } catch (failure: Exception) {
            bestEffortLogout(resolve(base, AccountRules.LOGOUT_PATH), current)
            throw failure
        }
    }

    private fun postSalt(url: String, username: String): SaltResponse {
        val body = RequestEncoder.encodeSalt(SaltRequest(username))
        return ServerAuthReplies.salt(jsonPost(url, body))
    }

    private fun postRegister(url: String, username: String, salt: ByteArray, verifier: String, installCode: String?) {
        val sharedParams = dev.breaker.shared.api.KdfParams(
            AccountRules.MEMORY_KIB, AccountRules.ITERATIONS, AccountRules.PARALLELISM,
        )
        val request = RegisterRequest(
            username, Base64.getEncoder().encodeToString(salt), sharedParams, AccountRules.KDF_VERSION, verifier,
            installCode,
        )
        val reply = jsonPost(url, RequestEncoder.encodeRegister(request))
        when (reply.status) {
            201 -> Unit
            409 -> throw AuthFailure(AuthFailureReason.USERNAME_TAKEN)
            429 -> throw AuthFailure(AuthFailureReason.RATE_LIMITED, ServerAuthReplies.retryAfterSeconds(reply.headers))
            403 -> throw AuthFailure(AuthFailureReason.REGISTRATION_CLOSED)
            else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        }
    }

    /**
     * The device list request: a GET with no body, the bearer the only header. The reply body is
     * not zeroed here; it is decoded into rows and not kept.
     */
    private fun bearerGet(url: String, bearer: String): AuthHttpReply {
        val headers: List<Pair<String, String>> = listOf("Authorization" to "Bearer $bearer")
        return try {
            http.send(AuthHttpRequest("GET", url, headers, null))
        } catch (unreachable: IOException) {
            throw AuthFailure(AuthFailureReason.SERVER_UNREACHABLE)
        } catch (portFailure: RuntimeException) {
            throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        }
    }

    /** Sends the body, then zeroes it: the array holds the auth verifier and is not read again. */
    private fun jsonPost(url: String, body: ByteArray): AuthHttpReply =
        try {
            http.send(AuthHttpRequest("POST", url, jsonHeaders, body))
        } catch (unreachable: IOException) {
            throw AuthFailure(AuthFailureReason.SERVER_UNREACHABLE)
        } catch (portFailure: RuntimeException) {
            throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        } finally {
            body.fill(0)
        }

    /**
     * The keys upload: a POST with the bearer of the new token. The body holds wrapped keys and is
     * zeroed on every path, then the reply is mapped by [ServerAuthReplies.keys].
     */
    private fun bearerKeysPost(base: String, bearer: String, body: ByteArray): Int? {
        try {
            val url = resolve(base, AccountRules.KEYS_PATH)
            val headers = jsonHeaders + listOf("Authorization" to "Bearer $bearer")
            val reply = try {
                http.send(AuthHttpRequest("POST", url, headers, body))
            } catch (unreachable: IOException) {
                throw AuthFailure(AuthFailureReason.SERVER_UNREACHABLE)
            } catch (portFailure: RuntimeException) {
                throw AuthFailure(AuthFailureReason.SERVER_ERROR)
            }
            return ServerAuthReplies.keys(reply)
        } finally {
            body.fill(0)
        }
    }

    /** The logout request is best effort: its reply is not read, and a failure of the port is ignored. */
    private fun bestEffortLogout(url: String, bearer: String) {
        try {
            http.send(AuthHttpRequest("POST", url, listOf("Authorization" to "Bearer $bearer"), null))
        } catch (offline: Exception) {
            // a failure of the port does not undo the local sign-out
        }
    }

    /**
     * Stores the session. If the save fails, the vault is cleared on a best-effort basis, the token
     * is revoked on a best-effort basis, then the failure is rethrown.
     */
    private fun store(base: String, session: AuthSession) {
        try {
            vault.save(SessionRecord.encode(session, base))
        } catch (saveFailure: Exception) {
            try {
                vault.clear()
            } catch (clearFailure: Exception) {
                saveFailure.addSuppressed(clearFailure)
            }
            bestEffortLogout(resolve(base, AccountRules.LOGOUT_PATH), session.token)
            throw saveFailure
        }
    }

    /**
     * Stores the session as [store] does. If that fails, the account keys the key step stored are
     * cleared too, in their own try so a failure of the clearing is only added to the first failure,
     * which is rethrown. With no key ports it is exactly [store].
     */
    private fun storeSession(base: String, session: AuthSession) {
        try {
            store(base, session)
        } catch (saveFailure: Exception) {
            try {
                keyPorts?.credentials?.wipeAll()
            } catch (wipeFailure: Exception) {
                saveFailure.addSuppressed(wipeFailure)
            }
            throw saveFailure
        }
    }

    private fun resolve(base: String, path: String): String =
        AccountRules.endpoint(base, path) ?: throw AuthFailure(AuthFailureReason.BAD_SERVER_ADDRESS)

    private fun requireUsername(username: String) {
        if (!AccountRules.isValidUsername(username)) throw AuthFailure(AuthFailureReason.BAD_USERNAME)
    }

    /**
     * The password change: re-keys every time. The stored record and the address are read once,
     * inside the caller's lock; nothing is sent unless a readable record exists, the stored
     * address is one of the configured server addresses and the stored keys open, because the
     * request must carry the old DEK wrapped under the new one. The old verifier is re-derived
     * from the old password against the account's current salt and parameters, fetched with the
     * salt call; the new verifier and the new key-encryption key come from one derivation of the
     * new password against a fresh salt. Every intermediate is wiped or zeroed on every path. The
     * previous slot is carried over ([PreviousKeySlot.Keep]): the server holds the old DEK wrapped
     * under the new one, and the record re-encryption that needs it is finished later, at the next
     * login. Returns the new key version, or null when nothing was sent. A store failure after
     * the server committed leaves the session untouched: the next login re-opens the keys, because
     * the login reply carries them.
     */
    internal fun doChangePassword(oldPassword: CharArray, newPassword: CharArray): Int? {
        val ports = keyPorts ?: throw AuthFailure(AuthFailureReason.KEYS_UNREADABLE)
        val storedRecord = loadOrNull() ?: return null
        val record = SessionRecord.decode(storedRecord) ?: return null
        val base = baseUrl()
        if (!ServerAddressMatch.oneOf(record.server, serverAddresses())) return null
        val url = AccountRules.endpoint(base, AccountRules.CHANGE_PASSWORD_PATH) ?: return null
        val stored = ports.credentials.readKeys()
            ?: throw AuthFailure(AuthFailureReason.KEYS_UNREADABLE)
        try {
            // While a previous key is held the change is refused before any request is sent;
            // finishing the re-key belongs to the finish flow, not to this call.
            if (stored.hasPreviousDek) throw AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED)
            val saltReply = postSalt(resolve(base, AccountRules.SALT_PATH), record.session.username)
            val oldSalt = Base64.getDecoder().decode(saltReply.salt)
            val oldParams = KdfParams(
                saltReply.kdfParams.memoryKib,
                saltReply.kdfParams.iterations,
                saltReply.kdfParams.parallelism,
                AccountRules.OUTPUT_LENGTH,
                saltReply.kdfVersion,
            )
            val newSalt = saltSource()
            if (newSalt.size != AccountRules.SALT_BYTES) throw KdfRefused(KdfRefusal.BAD_SALT_LENGTH)
            return withDerived(oldPassword, oldSalt, oldParams) { oldVerifier, _ ->
                withDerived(newPassword, newSalt, registerParams) { newVerifier, newKek ->
                    storeNewKeys(ports, oldVerifier, newVerifier, newKek, newSalt, stored, record, url)
                }
            }
        } finally {
            stored.wipe()
        }
    }

    /**
     * Generates the new keys, wraps everything the request needs, sends it with the stored
     * session's bearer and stores the new keys under the new version. Every byte this function
     * holds is zeroed or wiped on every path, including the failure paths. A refusal of the key
     * port becomes [AuthFailureReason.KEY_UPLOAD_REFUSED], as in the sign-in flow; a failure of
     * the key store becomes [AuthFailureReason.KEY_STORE_FAILED].
     */
    private fun storeNewKeys(
        ports: AccountKeyPorts,
        oldVerifier: String,
        newVerifier: String,
        newKek: KeyEncryptionKey,
        newSalt: ByteArray,
        stored: StoredAccountKeys,
        record: StoredSession,
        url: String,
    ): Int {
        val dek = refusingKeys(AuthFailureReason.KEY_UPLOAD_REFUSED) { ports.accountKeys.generateDataKey() }
        return try {
            val pair = refusingKeys(AuthFailureReason.KEY_UPLOAD_REFUSED) { ports.accountKeys.generateBoxKeyPair() }
            try {
                val wrappedDek = refusingKeys(AuthFailureReason.KEY_UPLOAD_REFUSED) {
                    ports.accountKeys.wrapDek(dek, newKek, newSalt)
                }
                try {
                    val wrappedBox = refusingKeys(AuthFailureReason.KEY_UPLOAD_REFUSED) {
                        ports.accountKeys.wrapBoxPrivateKey(pair.privateKey, dek)
                    }
                    try {
                        val publicBytes = pair.copyPublicKey()
                        try {
                            val wrappedPrev = refusingKeys(AuthFailureReason.KEY_UPLOAD_REFUSED) {
                                ports.accountKeys.wrapPreviousDek(stored.keys.dek, dek, stored.keyVersion)
                            }
                            try {
                                val body = refusingKeys(AuthFailureReason.KEY_UPLOAD_REFUSED) {
                                    RequestEncoder.encodeChangePassword(
                                        oldVerifier, newSalt,
                                        registerParams.memoryKib, registerParams.iterations,
                                        registerParams.parallelism, AccountRules.KDF_VERSION,
                                        newVerifier, wrappedDek.bytes, wrappedBox.bytes,
                                        publicBytes, stored.keyVersion + 1, wrappedPrev.bytes,
                                    )
                                }
                                try {
                                    val headers =
                                        jsonHeaders + listOf("Authorization" to "Bearer ${record.session.token}")
                                    val reply = try {
                                        http.send(AuthHttpRequest("POST", url, headers, body))
                                    } catch (unreachable: IOException) {
                                        throw AuthFailure(AuthFailureReason.SERVER_UNREACHABLE)
                                    } catch (portFailure: RuntimeException) {
                                        throw AuthFailure(AuthFailureReason.SERVER_ERROR)
                                    }
                                    val version = ServerAuthReplies.changePassword(reply)
                                    try {
                                        ports.credentials.saveKeys(
                                            AccountKeys(dek, pair.privateKey), version, PreviousKeySlot.Keep,
                                        )
                                    } catch (storeFailure: Exception) {
                                        throw AuthFailure(AuthFailureReason.KEY_STORE_FAILED)
                                    }
                                    version
                                } finally {
                                    body.fill(0)
                                }
                            } finally {
                                wrappedPrev.bytes.fill(0)
                            }
                        } finally {
                            publicBytes.fill(0)
                        }
                    } finally {
                        wrappedBox.bytes.fill(0)
                    }
                } finally {
                    wrappedDek.bytes.fill(0)
                }
            } finally {
                pair.wipe()
            }
        } finally {
            dek.wipe()
        }
    }

    /** Runs [block]; a refusal of the key port, or of a model constructor, becomes [reason]. */
    private fun <T> refusingKeys(reason: AuthFailureReason, block: () -> T): T =
        try {
            block()
        } catch (refused: CryptoRefused) {
            throw AuthFailure(reason)
        } catch (badInput: IllegalArgumentException) {
            throw AuthFailure(reason)
        }

    /**
     * The complete-reset flow: a person whose account was reset sets a new password with the
     * one-time reset code. No stored session is needed and none is read: the request goes to the
     * complete-reset route with no bearer. The reset code is a credential and travels as a
     * parameter only: it is never stored, never printed and never placed in a failure text; it
     * is turned into text exactly once, where it crosses into the request. The new password is
     * derived against a fresh salt and the account bootstraps keys exactly like a new account
     * (ADR-018) through the existing key flow. The 200 reply is login-shaped and settles like a
     * login; the one fixed 401 is [AuthFailureReason.COMPLETE_RESET_REFUSED]. Both the code and
     * the password arrays are wiped on every path.
     */
    internal fun doCompleteReset(username: String, resetCode: CharArray, newPassword: CharArray): AuthSession =
        try {
            requireUsername(username)
            if (!AccountRules.isLongEnough(newPassword)) throw AuthFailure(AuthFailureReason.WEAK_PASSWORD)
            val base = baseUrl()
            val url = resolve(base, AccountRules.COMPLETE_RESET_PATH)
            val sender = LoginSender(resolve(base, AccountRules.LOGIN_PATH), deviceName, this::jsonPost)
            val salt = saltSource()
            if (salt.size != AccountRules.SALT_BYTES) throw KdfRefused(KdfRefusal.BAD_SALT_LENGTH)
            // The one conversion of the code array, where it crosses into the request; the text
            // is transient and the array is wiped below on every path.
            val codeText = String(resetCode)
            val session = try {
                withDerived(newPassword, salt, registerParams) { verifier, kek ->
                    val login = ServerAuthReplies.completeReset(sender.send(url) { name ->
                        RequestEncoder.encodeCompleteReset(
                            username, codeText, Base64.getEncoder().encodeToString(salt),
                            registerParams.memoryKib, registerParams.iterations,
                            registerParams.parallelism, AccountRules.KDF_VERSION, verifier, name,
                        )
                    })
                    settleKeys(base, username, verifier, kek, salt, login, sender)
                }
            } catch (settleFailure: Exception) {
                if (guard != null && guard.beforeStoreEntered) {
                    try {
                        guard.abandon()
                    } catch (abandonFailure: Exception) {
                        // the original failure is what propagates; abandon must not mask it
                    }
                }
                throw settleFailure
            }
            try {
                revokePrevious()
                storeSession(base, session)
            } catch (storeFailure: Exception) {
                if (guard != null && guard.beforeStoreEntered) {
                    try {
                        guard.abandon()
                    } catch (abandonFailure: Exception) {
                        // the original failure is what propagates; abandon must not mask it
                    }
                }
                throw storeFailure
            }
            try {
                guard?.commit()
            } catch (commitFailure: Exception) {
                // A failed commit must not undo a stored sign-in: the marker stays set and the
                // start-up finish heals it (owner := the stored Known session id).
            }
            session
        } finally {
            resetCode.fill('\u0000')
            newPassword.fill('\u0000')
        }

}
