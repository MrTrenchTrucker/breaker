package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.sync.PendingSealedTransport
import dev.breaker.dictation.sync.PullTransportResult

/**
 * The app's [PendingSealedTransport] (ADR-018): one `GET /v1/sync/pending-sealed` with the user's
 * token, over the same adapter the pull uses, so it answers the same way: the status and the body text
 * exactly as received, or Unreachable when there is no session, the address is blank, the connection
 * fails, the reply is over the cap or is not UTF-8. It never throws for those. The route takes no
 * query, so the query is always empty.
 */
internal class PendingSealedHttpTransport(private val http: PullHttpTransport) : PendingSealedTransport {

    override fun fetch(): PullTransportResult = http.fetchPath(PATH, "")

    companion object {
        const val PATH: String = "/v1/sync/pending-sealed"
    }
}

/**
 * Builds the pending-sealed fetch, or null unless [syncOn]. The step before a password change
 * passes true in every build, because the change deletes the waiting results.
 *
 * The limits mirror the pull's connect 10_000 ms and read 30_000 ms; the reply cap is 8_388_608 bytes,
 * the sync module's own 8 MiB body cap (`PendingSealedDecoder.MAX_BODY_CHARS`), so a list the decoder
 * would refuse is not read whole into memory. It stays under CallLimits.MAX_BYTES_REPLY. The address
 * comes from [serverUrl], read on every request, and the token from [addressedSession]; neither is kept.
 * [onRefused] is told the session of a call answered with 401.
 */
internal fun pendingSealedTransport(
    syncOn: Boolean,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
    transport: HttpTransport? = null,
    onRefused: (AddressedSession) -> Unit = {},
): PendingSealedTransport? =
    if (!syncOn) null else PendingSealedHttpTransport(
        PullHttpTransport(
            transport = transport ?: JdkHttpTransport(serverUrl),
            limits = CallLimits(10_000, 30_000, 8_388_608L),
            addressedSession = addressedSession,
            onRefused = onRefused,
        ),
    )
