package dev.breaker.server.syncapi.transcriptions

import dev.breaker.server.syncapi.auth.KeyPatterns
import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.KeyBundle
import dev.breaker.server.syncapi.accounts.StoreKeysResult
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A push whose key_version is above the account's stored version, or below it, answers 409 -
 * and each refusal has its own body, so the client is told WHICH case it hit.
 *
 * Pins: TranscriptionStore.kt push (RefusedAboveAccount above the row lookup, RefusedLower
 * below the account's version) and SyncRoutes.kt (RefusedAboveAccount -> respondAboveAccount,
 * RefusedLower -> respondLowerRefused, each 409 with its own text).
 *
 * Named planted break this must go red on: in the SyncRoutes.kt when-block, RefusedLower
 * answers the above-account body instead of its own.
 *
 * Fixtures: pushes at key_version 1 and above carry a VALID frame (examples/
 * record_frame_vectors.json "plus-and-slash"), because SyncPushBody.kt checks frame shape at
 * the version-1 floor before the store is reached; the below-version push at key_version 0
 * is not decoded at all, so it carries a plain base64 spelling. Which 400-or-409 body a bad
 * frame would answer is a body-check matter, not this pin.
 */
internal class PushKeyVersionConflictTest : TempDatabaseTest() {

    // register leaves the account at key_version 0; one storeKeys brings it to 1.
    private class World(
        val temp: TempDatabase,
        val tokenStore: TokenStore,
        val store: TranscriptionStore,
        val accountId: Long,
        val token: String,
    )

    private fun openKeyedWorld(name: String, seed: Int): World {
        val temp = openTemp()
        val accountId = TokenFixtures.register(temp, name, seed).accountId
        val stored = runBlocking {
            AccountFixtures.newStore(temp).storeKeys(
                accountId,
                KeyBundle(KeyPatterns.wrappedDek(), KeyPatterns.wrappedBoxPrivkey(), KeyPatterns.boxPubkey()),
            )
        }
        assertTrue("sync-api: control: the keys must be stored first, got $stored", stored is StoreKeysResult.Stored)
        val tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val store = SyncRouteTestSupport.newStore(temp, AccountFixtures.fixedClock)
        val token = SyncRouteTestSupport.sessionToken(tokenStore, accountId)
        return World(temp, tokenStore, store, accountId, token)
    }

    // A valid frame for pushes at key_version 1 and above (see the class doc).
    private val validFrame = "++++++++++++++++/////////////////////w=="

    private fun World.push(keyVersion: String, clientId: String): SyncReply =
        SyncRouteTestSupport.postSync(
            tokenStore,
            store,
            token,
            SyncRouteTestSupport.pushBody(clientId, keyVersion, validFrame),
        )

    @Test
    fun `a push above the stored key version answers 409 with the above-account body`() {
        val world = openKeyedWorld("alice", 1)
        val reply = world.push("2", SyncRouteTestSupport.CLIENT_ID)
        assertEquals("a push above the stored key version must answer 409", 409, reply.status.value)
        assertEquals("the above-account push must answer its own body", SyncRouteTestSupport.ABOVE_ACCOUNT_BODY, reply.body)
    }

    @Test
    fun `a push below the stored key version answers 409 with the lower-refused body`() {
        val world = openKeyedWorld("bob", 2)
        val reply = world.push("0", SyncRouteTestSupport.OTHER_CLIENT_ID)
        assertEquals("a push below the stored key version must answer 409", 409, reply.status.value)
        assertEquals("the below-version push must answer its own body", SyncRouteTestSupport.LOWER_REFUSED_BODY, reply.body)
    }

    @Test
    fun `a push at the stored key version stores, and the two 409 bodies differ`() {
        val world = openKeyedWorld("carol", 3)

        // The account is keyed at version 1 (register = 0, one storeKeys = 1): a push AT the
        // version is the good path and must answer 204.
        val atVersion = world.push("1", SyncRouteTestSupport.CLIENT_ID)
        assertEquals("a push at the stored key version must store (204)", 204, atVersion.status.value)

        // Control: the two 409 bodies must be different strings, or the pins above could not
        // tell the two cases apart.
        assertNotEquals(
            "control: the above-account and lower-refused bodies must differ",
            SyncRouteTestSupport.ABOVE_ACCOUNT_BODY,
            SyncRouteTestSupport.LOWER_REFUSED_BODY,
        )
    }
}
