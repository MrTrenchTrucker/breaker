package dev.breaker.server.syncapi.transcriptions

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.TokenFixtures
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The server never opens transcription text. EXACT SCOPE (SyncPushBody.kt): at key_version 1
 * and above the push body IS checked for frame shape and the frame header IS split
 * (RecordFrame.split reads nonce, ciphertext and tag) - but the server never decrypts or reads
 * the plaintext; at key_version 0 it does not decode the sealed text at all (no padding-bit
 * check either). In BOTH cases the spelling the client sent is carried to the stored row and
 * back out to the feed page unchanged: no decode-and-re-encode, no trim, no character
 * dropped or altered.
 *
 * Pins: SyncPushBody.kt (v0: no decode; v1+: shape check only), TranscriptionStore.kt push ->
 * insertRow (the stored value is the sent value), SyncRoutes.kt (the feed renders the stored
 * value back out).
 *
 * Fixtures: the version-1 frames are the literal vectors of examples/record_frame_vectors.json
 * (plus-and-slash; 28 decoded bytes = RecordFrame.MIN_FRAME_BYTES, nonce 12 + ciphertext 0 +
 * tag 16), valid at the version-1 floor. The version-0 texts follow the SyncPushBody.kt prose:
 * "aGVsbG9=" is a non-canonical spelling (trailing bits set) that only key_version 0 accepts.
 *
 * Named planted break this must go red on: insertRow stores the sealed frame with its final
 * character dropped.
 */
internal class SealedTextNeverOpenedTest : TempDatabaseTest() {

    // examples/record_frame_vectors.json "plus-and-slash": nonce 12 + ciphertext 0 + tag 16;
    // '+' and '/' are both standard base64, so the spelling survives only if nothing rewrites it.
    private val plusSlashFrame = "++++++++++++++++/////////////////////w=="

    // A non-canonical spelling at key_version 0: the trailing bits of the last character are
    // set, so a decode-then-re-encode round trip rewrites it to "aGVsbG8=".
    private val nonCanonicalText = "aGVsbG9="

    private fun rawRowEncrypted(temp: TempDatabase, clientId: String): String = inTransaction(temp) { connection ->
        connection.prepareStatement(
            "SELECT encrypted FROM transcriptions WHERE client_id = ?",
        ).use { statement ->
            statement.setString(1, clientId)
            statement.executeQuery().use { rows ->
                assertTrue("sync-api: control: the pushed row must exist", rows.next())
                rows.getString(1)
            }
        }
    }

    // The version-1 floor path: the account is KEYED at version 1 (register leaves
    // key_version 0, one storeKeys brings it to 1), and a valid vector frame pushed at
    // key_version 1 is stored and handed back out exactly as spelled, '+' and '/' included.
    @Test
    fun `a valid frame at the version one floor lands and leaves byte-for-byte as sent`() {
        val temp = openTemp()
        val accountStore = AccountFixtures.newStore(temp)
        val register = TokenFixtures.register(temp, "alice", 1)
        kotlinx.coroutines.runBlocking {
            accountStore.storeKeys(register.accountId, dev.breaker.server.syncapi.accounts.KeyBundle(
                dev.breaker.server.syncapi.auth.KeyPatterns.wrappedDek(),
                dev.breaker.server.syncapi.auth.KeyPatterns.wrappedBoxPrivkey(),
                dev.breaker.server.syncapi.auth.KeyPatterns.boxPubkey(),
            ))
        }
        val tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val store = SyncRouteTestSupport.newStore(temp, AccountFixtures.fixedClock)
        val token = SyncRouteTestSupport.sessionToken(tokenStore, register.accountId)

        val reply = SyncRouteTestSupport.postSync(
            tokenStore,
            store,
            token,
            SyncRouteTestSupport.pushBody(SyncRouteTestSupport.CLIENT_ID, "1", plusSlashFrame),
        )
        assertEquals("sync-api: the push must be stored (204)", 204, reply.status.value)

        assertEquals(
            "sync-api: the stored row must hold the sealed frame exactly as the client sent it",
            plusSlashFrame,
            rawRowEncrypted(temp, SyncRouteTestSupport.CLIENT_ID),
        )
        val page = SyncRouteTestSupport.getPage(tokenStore, store, token, null)
        assertEquals(200, page.status.value)
        assertTrue(
            "sync-api: the feed page must hand the sealed frame back out unchanged, got: ${page.body}",
            page.body.contains("\"encrypted\":\"$plusSlashFrame\""),
        )
    }

    // The key_version 0 path: an UNKEYED account (register leaves key_version 0) takes a
    // non-canonical spelling the version-1 floor would refuse, and stores it as sent.
    @Test
    fun `at key version zero a non-canonical spelling is stored as sent, not decoded`() {
        val temp = openTemp()
        // Registered but never keyed: the account row is at key_version 0, and a push at
        // key_version 0 is the at-version good path for it.
        val accountId = TokenFixtures.register(temp, "bob", 2).accountId
        val tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val store = SyncRouteTestSupport.newStore(temp, AccountFixtures.fixedClock)
        val token = SyncRouteTestSupport.sessionToken(tokenStore, accountId)

        // Control: the two spellings decode to the SAME bytes, so only a decode-then-re-encode
        // could rewrite the sent one. If this control fails the test proves nothing.
        assertEquals(
            "sync-api: control: the non-canonical text must decode to the canonical bytes",
            Base64.getDecoder().decode("aGVsbG8=").toList(),
            Base64.getDecoder().decode(nonCanonicalText).toList(),
        )

        val reply = SyncRouteTestSupport.postSync(
            tokenStore,
            store,
            token,
            SyncRouteTestSupport.pushBody(SyncRouteTestSupport.CLIENT_ID, "0", nonCanonicalText),
        )
        assertEquals("sync-api: the push must be stored (204)", 204, reply.status.value)

        assertEquals(
            "sync-api: the stored row must hold the non-canonical spelling as sent, not its canonical form",
            nonCanonicalText,
            rawRowEncrypted(temp, SyncRouteTestSupport.CLIENT_ID),
        )
        val page = SyncRouteTestSupport.getPage(tokenStore, store, token, null)
        assertTrue(
            "sync-api: the feed page must return the non-canonical spelling unchanged, got: ${page.body}",
            page.body.contains("\"encrypted\":\"$nonCanonicalText\""),
        )
    }
}
