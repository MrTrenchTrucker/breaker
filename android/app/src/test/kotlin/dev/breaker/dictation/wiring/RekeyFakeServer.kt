package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.core.model.AuthVerifier
import dev.breaker.dictation.core.model.DerivedKeys
import dev.breaker.dictation.core.model.KdfParams
import dev.breaker.dictation.core.model.KeyEncryptionKey
import dev.breaker.dictation.core.port.KeyDerivation
import dev.breaker.dictation.crypto.AccountKeyServiceImpl
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

private fun digest(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

/** A quick stand-in for the slow key derivation: the keys depend on the password only. */
internal class QuickDerivation : KeyDerivation {
    override fun deriveKeys(password: CharArray, salt: ByteArray, kdfParams: KdfParams): DerivedKeys {
        val text = String(password)
        return DerivedKeys(KeyEncryptionKey(digest("kek:$text")), AuthVerifier(digest("verifier:$text")))
    }
}

internal class FakeRow(val keyVersion: Int, val encrypted: String, val change: Long)

/** One account as the server keeps it: the wrapped keys, the previous wrapped key and the rows. */
internal class FakeAccount(val name: String, val id: Long, password: String, var keyVersion: Int) {
    var wrappedDek: String
    var wrappedBox: String
    var boxPublic: String
    var previousWrapped: String? = null
    val rows: LinkedHashMap<String, FakeRow> = LinkedHashMap()
    var change: Long = 0L

    init {
        val service = AccountKeyServiceImpl()
        val dek = service.generateDataKey()
        val pair = service.generateBoxKeyPair()
        val kek = KeyEncryptionKey(digest("kek:$password"))
        wrappedDek = base64(service.wrapDek(dek, kek, ByteArray(16)).bytes)
        wrappedBox = base64(service.wrapBoxPrivateKey(pair.privateKey, dek).bytes)
        boxPublic = base64(pair.copyPublicKey())
    }

    fun put(clientId: String, keyVersion: Int, encrypted: String) {
        change += 1
        rows[clientId] = FakeRow(keyVersion, encrypted, change)
    }

    /** The server's rule: the previous wrapped key goes when no row is below the account version. */
    fun settle() {
        if (rows.values.none { it.keyVersion < keyVersion }) previousWrapped = null
    }

    fun loginJson(token: String): String {
        val previous = previousWrapped?.let { ",\"prev_wrapped_dek\":\"$it\"" } ?: ""
        return "{\"token\":\"$token\",\"role\":\"user\",\"account_id\":$id,\"key_version\":$keyVersion," +
            "\"wrapped_dek\":\"$wrappedDek\",\"wrapped_box_privkey\":\"$wrappedBox\"," +
            "\"box_pubkey\":\"$boxPublic\"$previous}"
    }
}

/**
 * One server behind both ports of the phone: the account calls and the record calls. It keeps the rows of each
 * account apart and answers 401 to a token that is signed out. A push gets 409 above the account version and
 * below the stored version, and 204 with no change at the stored version. A password change ends the other
 * sessions of the account. [atUploadArrival] and [afterUpload] run between two requests, on the calling
 * thread, with the number of the upload.
 */
internal class RekeyFakeServer : AuthHttp, HttpTransport {
    val accounts: LinkedHashMap<String, FakeAccount> = LinkedHashMap()
    private val tokens: MutableMap<String, FakeAccount> = HashMap()
    private var issued = 0
    private var uploads = 0

    /** The bearer of each record request, in order. */
    val recordBearers: MutableList<String> = mutableListOf()
    var changeRequests: Int = 0
    var atUploadArrival: (Int) -> Unit = {}
    var afterUpload: (Int) -> Unit = {}

    /** When false, a logout is answered and its token stays alive. */
    var honourLogout: Boolean = true

    /** The account that the next hand-off exchange signs in. */
    var handoffAccount: FakeAccount? = null

    /** The network drops for the record calls once this many uploads are stored; null leaves it up. */
    var cutAfterUploads: Int? = null

    fun add(account: FakeAccount) {
        accounts[account.name] = account
    }

    private fun field(body: String, name: String): String =
        Regex("\"$name\":\"([^\"]*)\"").find(body)!!.groupValues[1]

    private fun number(body: String, name: String): Int =
        Regex("\"$name\":(\\d+)").find(body)!!.groupValues[1].toInt()

    private fun json(status: Int, text: String) = AuthHttpReply(status, text.toByteArray())

    private fun bearer(headers: List<Pair<String, String>>): String =
        headers.first { it.first == "Authorization" }.second.removePrefix("Bearer ")

    override fun send(request: AuthHttpRequest): AuthHttpReply {
        val body = request.body?.let { String(it, Charsets.UTF_8) } ?: ""
        return when {
            request.url.endsWith("/v1/auth/salt") -> json(
                200,
                "{\"salt\":\"${base64(ByteArray(16))}\",\"kdf_params\":" +
                    "{\"memory_kib\":65536,\"iterations\":3,\"parallelism\":1},\"kdf_version\":1}",
            )
            request.url.endsWith("/v1/auth/login") -> {
                val account = accounts.getValue(field(body, "username"))
                issued += 1
                val token = "token-${account.name}-$issued"
                tokens[token] = account
                json(200, account.loginJson(token))
            }
            request.url.endsWith("/v1/auth/logout") -> {
                if (honourLogout) tokens.remove(bearer(request.headers))
                json(204, "")
            }
            request.url.endsWith("/v1/auth/change-password") -> change(bearer(request.headers), body)
            request.url.endsWith("/v1/auth/handoff/exchange") -> exchange(handoffAccount!!)
            else -> json(404, "")
        }
    }

    private fun exchange(account: FakeAccount): AuthHttpReply {
        issued += 1
        val token = "token-${account.name}-$issued-".padEnd(43, 'x')
        tokens[token] = account
        return json(
            200,
            "{\"token\":\"$token\",\"role\":\"user\",\"key_version\":${account.keyVersion}," +
                "\"sealed_package\":\"${base64(ByteArray(48) { 1 })}\",\"username\":\"${account.name}\"," +
                "\"account_id\":${account.id}}",
        )
    }

    private fun change(token: String, body: String): AuthHttpReply {
        changeRequests += 1
        val account = tokens[token] ?: return json(401, "")
        if (account.previousWrapped != null) return json(409, "")
        if (number(body, "new_key_version") != account.keyVersion + 1) return json(400, "")
        account.keyVersion += 1
        account.wrappedDek = field(body, "new_wrapped_dek")
        account.wrappedBox = field(body, "new_wrapped_box_privkey")
        account.boxPublic = field(body, "new_box_pubkey")
        account.previousWrapped = field(body, "prev_wrapped_dek")
        account.settle()
        tokens.entries.removeAll { it.value === account && it.key != token }
        return json(200, "{\"key_version\":${account.keyVersion}}")
    }

    override fun send(request: CallRequest): BytesReply {
        val cut = cutAfterUploads
        if (cut != null && uploads >= cut) throw IOException("the network is gone")
        val token = bearer(request.headers)
        recordBearers += token
        return if (request.url.endsWith("/v1/sync")) upload(token, String(request.body!!, Charsets.UTF_8)) else list(token)
    }

    private fun upload(token: String, body: String): BytesReply {
        val arriving = uploads + 1
        atUploadArrival(arriving)
        val account = tokens[token] ?: return BytesReply(401, ByteArray(0))
        val clientId = field(body, "client_id")
        val version = number(body, "key_version")
        val stored = account.rows[clientId]
        val lower = if (stored == null) version < account.keyVersion else version < stored.keyVersion
        if (version > account.keyVersion || lower) return BytesReply(409, ByteArray(0))
        if (stored == null || version > stored.keyVersion) {
            account.put(clientId, version, field(body, "encrypted").replace("\\/", "/"))
            account.settle()
        }
        uploads = arriving
        afterUpload(arriving)
        return BytesReply(204, ByteArray(0))
    }

    private fun list(token: String): BytesReply {
        val account = tokens[token] ?: return BytesReply(401, ByteArray(0))
        val items = account.rows.entries.joinToString(",") { (clientId, row) ->
            "{\"client_id\":\"$clientId\",\"change\":${row.change},\"deleted\":false," +
                "\"key_version\":${row.keyVersion},\"encrypted\":\"${row.encrypted}\"," +
                "\"stored_at\":\"2026-01-01T00:00:00Z\"}"
        }
        val page = "{\"items\":[$items],\"next\":\"${account.id}-${account.change}\",\"more\":false}"
        return BytesReply(200, page.toByteArray())
    }

    override fun open(request: CallRequest): StreamReply = throw UnsupportedOperationException("not used")
}
