package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.auth.client.WaitingCopiesFailure
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.sync.PullTransportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A vault that holds a set of keys at version 3; every read is a fresh copy. */
private class WcVault : CredentialVault {
    override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: PreviousKeySlot) = Unit

    override fun readKeys(): StoredAccountKeys? {
        val keys = AccountKeys(DataEncryptionKey(ByteArray(32) { 1 }), BoxPrivateKey(ByteArray(32) { 2 }))
        try {
            return StoredAccountKeys(keys, 3)
        } finally {
            keys.wipe()
        }
    }

    override fun wipeAll() = Unit
}

/** Answers every request with the given reply and keeps the requests. No network. */
private class WcTransport(private val reply: BytesReply) : HttpTransport {
    val requests = mutableListOf<CallRequest>()

    override fun send(request: CallRequest): BytesReply {
        requests.add(request)
        return reply
    }

    override fun open(request: CallRequest): dev.breaker.dictation.http.StreamReply =
        throw UnsupportedOperationException("open is not used by the waiting step")
}

/**
 * The app's side of saving the waiting agent results before a password change: the parts the wiring hands to
 * the converting call, its answer handed back unchanged, the root holder the auth service reads, and the
 * sentence of a stopped change. The converting call itself belongs to the sync module and is a stand-in here.
 */
class WaitingCopiesWiringTest {
    private val base = "https://server.test"

    private fun session(): AddressedSession =
        AddressedSession(base, AuthSession("u1", "user", "token-a", UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L))

    @Test
    fun `the converting call gets the record keys and the pending fetch with no sync switch`() {
        val transport = WcTransport(BytesReply(200, "[]".toByteArray()))
        var version = -1
        var portIsTheCryptoOne = false
        var body: String? = null

        val answer = convertWaitingCopiesWith({ WcVault() }, { base }, { session() }, transport) { pending, keys, _ ->
            portIsTheCryptoOne = keys is RecordKeysImpl
            version = keys.currentKeyVersion()
            body = (pending.fetch() as PullTransportResult.Answered).body
            0
        }

        assertEquals("app: the answer must be that of the converting call", 0, answer)
        assertTrue("app: the keys must be the crypto module's record keys", portIsTheCryptoOne)
        assertEquals("app: the keys must be read from the given vault", 3, version)
        assertEquals("app: the list text must reach the converting call as received", "[]", body)
        val request = transport.requests.single()
        assertEquals(CallMethod.GET, request.method)
        assertEquals("$base/v1/sync/pending-sealed", request.url)
        assertEquals(listOf("Authorization" to "Bearer token-a"), request.headers)
    }

    @Test
    fun `a stop and a lost count of the converting call are handed back unchanged`() {
        val transport = WcTransport(BytesReply(200, ByteArray(0)))

        assertNull(convertWaitingCopiesWith({ WcVault() }, { base }, { session() }, transport) { _, _, _ -> null })
        assertEquals(2, convertWaitingCopiesWith({ WcVault() }, { base }, { session() }, transport) { _, _, _ -> 2 })
        assertTrue("app: the wiring must send no request of its own", transport.requests.isEmpty())
    }

    @Test
    fun `with no session the pending fetch answers unreachable and sends nothing`() {
        val transport = WcTransport(BytesReply(200, "[]".toByteArray()))
        var fetched: PullTransportResult? = null

        convertWaitingCopiesWith({ WcVault() }, { base }, { null }, transport) { pending, _, _ ->
            fetched = pending.fetch()
            null
        }

        assertEquals(PullTransportResult.Unreachable, fetched)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `the root holder has nothing to convert until it is set and is read on every call`() {
        val rekey = RekeyWiring({ error("app: the crypto service is not used here") }) {
            error("app: the auth service is not used here")
        }

        assertEquals(0, rekey.waitingCopies.convertAll())
        rekey.waiting = { null }
        assertNull(rekey.waitingCopies.convertAll())
        rekey.waiting = { 4 }
        assertEquals(4, rekey.waitingCopies.convertAll())
    }

    @Test
    fun `a stopped waiting step settles to a failure that carries its sentence`() {
        assertEquals(
            ChangeOutcome.Failed(WaitingCopiesFailure().message),
            outcomeOf { throw WaitingCopiesFailure() },
        )
    }
}
