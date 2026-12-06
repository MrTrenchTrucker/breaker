package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import java.io.ByteArrayInputStream
import java.io.IOException

internal const val TRAINING_BASE = "http://192.168.1.20:8080"
internal const val TRAINING_TOKEN = "token-secret-7"

internal fun trainingSession(base: String = TRAINING_BASE): AddressedSession =
    AddressedSession(base, AuthSession("u1", "user", TRAINING_TOKEN, UserRole.USER, setOf(TokenScope.TRANSCRIBE)))

/**
 * A transport the training tests script by hand: each send or open takes the next scripted answer (a reply or
 * an exception to throw) and records the request. With nothing scripted, a call fails the test loudly.
 */
internal class TrainingFakeTransport : HttpTransport {
    val requests = ArrayList<CallRequest>()
    private val sends = ArrayDeque<() -> BytesReply>()
    private val opens = ArrayDeque<() -> StreamReply>()

    /** Set to true when a scripted stream reply is closed. */
    var streamClosed: Boolean = false

    fun reply(status: Int, body: String = "", headers: List<Pair<String, String>> = emptyList()) {
        sends.addLast { BytesReply(status, body.toByteArray(Charsets.UTF_8), headers) }
    }

    fun failSend(e: IOException) {
        sends.addLast { throw e }
    }

    fun stream(status: Int, body: ByteArray, headers: List<Pair<String, String>>) {
        opens.addLast {
            val input = object : ByteArrayInputStream(body) {
                override fun close() {
                    streamClosed = true
                    super.close()
                }
            }
            StreamReply(status, null, "application/octet-stream", body.size.toLong(), input, headers)
        }
    }

    fun failOpen(e: IOException) {
        opens.addLast { throw e }
    }

    override fun send(request: CallRequest): BytesReply {
        requests.add(request)
        val next = sends.removeFirstOrNull() ?: throw AssertionError("an unscripted send call was made")
        return next()
    }

    override fun open(request: CallRequest): StreamReply {
        requests.add(request)
        val next = opens.removeFirstOrNull() ?: throw AssertionError("an unscripted open call was made")
        return next()
    }
}
