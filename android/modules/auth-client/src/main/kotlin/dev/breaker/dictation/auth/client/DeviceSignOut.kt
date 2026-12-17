package dev.breaker.dictation.auth.client

import java.io.IOException

/**
 * The two sign-out calls of the device list: one device by its id, and every other device of the
 * account, one DELETE per row. Both read the stored record and the address the way the device list
 * read does, and both send only the stored bearer as the header. The vault is never cleared here.
 * The caller holds the service lock.
 */
internal class DeviceSignOut(
    private val baseUrl: () -> String,
    private val http: AuthHttp,
    private val serverAddresses: () -> List<String>,
    private val loadRecord: () -> String?,
) {
    /**
     * One device: true when the server answered 204, false when it answered 404 (already gone).
     * Null when nothing was sent.
     */
    fun device(id: Long): Boolean? {
        val stored = loadRecord() ?: return null
        val record = SessionRecord.decode(stored) ?: return null
        val base = baseUrl()
        if (!ServerAddressMatch.oneOf(record.server, serverAddresses())) return null
        val url = AccountRules.endpoint(base, deviceUrlPath(id)) ?: return null
        return deleteOne(url, record.session.token)
    }

    /**
     * Every other device: the list is read, then one DELETE goes to each row whose current flag is
     * false, in list order, at most [DeviceListDecoder.MAX_ROWS] rows. Returns how many rows were
     * counted, a 404 counting as gone, or null when nothing was sent. A failure stops the calls.
     */
    fun others(): Int? {
        val stored = loadRecord() ?: return null
        val record = SessionRecord.decode(stored) ?: return null
        val base = baseUrl()
        if (!ServerAddressMatch.oneOf(record.server, serverAddresses())) return null
        val listUrl = AccountRules.endpoint(base, AccountRules.DEVICES_PATH) ?: return null
        val rows = ServerAuthReplies.devices(send("GET", listUrl, record.session.token))
        val urls = rows.filter { !it.current }
            .take(DeviceListDecoder.MAX_ROWS)
            .map { AccountRules.endpoint(base, deviceUrlPath(it.id)) ?: return null }
        var counted = 0
        for (url in urls) {
            deleteOne(url, record.session.token)
            counted += 1
        }
        return counted
    }

    private fun deviceUrlPath(id: Long): String = AccountRules.DEVICES_PATH + "/" + id

    private fun deleteOne(url: String, bearer: String): Boolean {
        val reply = send("DELETE", url, bearer)
        return when (reply.status) {
            204 -> true
            404 -> false
            401 -> throw AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
            else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        }
    }

    private fun send(method: String, url: String, bearer: String): AuthHttpReply {
        val headers: List<Pair<String, String>> = listOf("Authorization" to "Bearer $bearer")
        return try {
            http.send(AuthHttpRequest(method, url, headers, null))
        } catch (unreachable: IOException) {
            throw AuthFailure(AuthFailureReason.SERVER_UNREACHABLE)
        } catch (portFailure: RuntimeException) {
            throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        }
    }
}
