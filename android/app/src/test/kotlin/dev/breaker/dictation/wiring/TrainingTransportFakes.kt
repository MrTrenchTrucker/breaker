package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * A transport that answers what a test scripted and remembers every request it was given. [failure], when set, is
 * thrown by both calls. The send call answers [reply]; the open call answers [stream].
 */
internal class ScriptedTrainingTransport : HttpTransport {
    val sent: MutableList<CallRequest> = ArrayList()
    var reply: BytesReply = BytesReply(200, ByteArray(0))
    var stream: StreamReply? = null
    var failure: IOException? = null

    override fun send(request: CallRequest): BytesReply {
        sent.add(request)
        failure?.let { throw it }
        return reply
    }

    override fun open(request: CallRequest): StreamReply {
        sent.add(request)
        failure?.let { throw it }
        return checkNotNull(stream) { "app: no stream was scripted for the open call" }
    }
}

/** A body that remembers whether it was closed, and can fail while it is read. */
internal class TrackedBody(bytes: ByteArray, private val failAfterRead: IOException? = null) : InputStream() {
    private val inner = ByteArrayInputStream(bytes)
    var closed: Boolean = false

    override fun read(): Int = inner.read()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        failAfterRead?.let { throw it }
        return inner.read(buffer, offset, length)
    }

    override fun close() {
        closed = true
    }
}

/** The address and the bearer of one call, as the app's session supplier gives them. */
internal fun trainingSession(base: String = "https://server.example", token: String = "token-one"): AddressedSession =
    AddressedSession(base, AuthSession("user-1", "someone", token, UserRole.USER, emptySet(), 1L))

/** An open reply with [status], [headers] and [body]. */
internal fun trainingStream(status: Int, headers: List<Pair<String, String>>, body: TrackedBody): StreamReply =
    StreamReply(status, null, "application/octet-stream", -1L, body, headers)
