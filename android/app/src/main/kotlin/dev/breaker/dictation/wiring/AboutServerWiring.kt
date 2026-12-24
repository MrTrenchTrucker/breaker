package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.dictation.ui.screen.settings.ServerAddressStatus
import java.io.IOException

/**
 * The About screen's server lines: the address, whether it answers, and the server's version.
 *
 * [open] shows at once what the cache already knows, then asks on [background]: [measure] dials the stored
 * addresses, [status] reads the answers, and [version] asks for the server's version, unless no address
 * answered. Every result comes back on [main]. [release] drops what comes back after the screen is closed. [address] is the first stored address,
 * shown while none is in use; a blank one shows no server line. A step that throws leaves the screen as it is.
 */
internal class AboutServerWiring(
    private val control: AboutControl,
    private val background: Background,
    private val main: MainPost,
    private val status: () -> ServerAddressStatus,
    private val address: () -> String,
    private val measure: () -> Unit,
    private val version: () -> String?,
) {
    private var released: Boolean = false

    fun open() {
        val cached: ServerFacts? = facts()
        show(cached ?: ServerFacts(null, null), null)
        try {
            background.submit { ask() }
        } catch (e: Exception) {
            // the screen keeps what the cache knew
        }
    }

    /** The screen is closed: a late answer draws nothing. */
    fun release() {
        released = true
    }

    /** Runs on [background]. */
    private fun ask() {
        orNull { measure() }
        val measured: ServerFacts = facts() ?: return
        main.post { show(measured, null) }
        if (measured.connected == false) return
        val found: String = orNull { version() } ?: return
        main.post { show(measured, found) }
    }

    private fun show(facts: ServerFacts, found: String?) {
        if (!released) control.showServer(facts.address, facts.connected, found)
    }

    /** One reading of the status, or null when a reading throws. */
    private fun facts(): ServerFacts? = orNull {
        when (val now = status()) {
            is ServerAddressStatus.InUse -> ServerFacts(now.address, true)
            ServerAddressStatus.NoneAnswered -> ServerFacts(address().ifBlank { null }, false)
            ServerAddressStatus.Checking -> ServerFacts(address().ifBlank { null }, null)
        }
    }

    private fun <T> orNull(step: () -> T): T? =
        try {
            step()
        } catch (e: Exception) {
            null
        }

    private data class ServerFacts(val address: String?, val connected: Boolean?)
}

/**
 * Asks the server for its version, for an admin only: `GET /v1/admin/health` with the bearer of one addressed
 * session over the app's [HttpTransport].
 *
 * The token is built into the header and appears in nothing else; nothing is logged. A person who is not an
 * admin sends nothing. Every other outcome than a 200 with `{"status":"ok","git_tag":"..."}` is null.
 */
internal class ServerVersionAsk(
    private val transport: HttpTransport,
    private val addressedSession: () -> AddressedSession?,
) {
    fun ask(): String? {
        val session = addressedSession() ?: return null
        if (!appIsAdmin { session } || session.base.isBlank()) return null
        val call = CallRequest(
            method = CallMethod.GET,
            url = session.base.removeSuffix("/") + HEALTH_PATH,
            headers = listOf("Authorization" to "Bearer " + session.session.token),
            body = null,
            limits = CallLimits(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, MAX_REPLY_BYTES),
        )
        val reply = try {
            transport.send(call)
        } catch (_: HttpRefusal) {
            return null
        } catch (_: IOException) {
            return null
        }
        if (reply.status != STATUS_OK) return null
        return REPLY.matchEntire(reply.body.toString(Charsets.UTF_8))?.groupValues?.get(1)
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS: Int = 1_500
        const val READ_TIMEOUT_MS: Int = 5_000
        const val MAX_REPLY_BYTES: Long = 4_096L
        const val HEALTH_PATH: String = "/v1/admin/health"
        const val STATUS_OK: Int = 200

        /** The reply as the server writes it; a tag with a quote, a backslash or a control character is not shown. */
        val REPLY: Regex = Regex("""\s*\{\s*"status"\s*:\s*"ok"\s*,\s*"git_tag"\s*:\s*"([^"\\\u0000-\u001F]+)"\s*\}\s*""")
    }
}
