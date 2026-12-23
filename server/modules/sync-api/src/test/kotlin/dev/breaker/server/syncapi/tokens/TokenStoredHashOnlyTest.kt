package dev.breaker.server.syncapi.tokens

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tokens are stored only as a SHA-256 hash: after a session is issued, the raw tokens row
 * holds exactly SHA-256 of the secret's 43-character text (TokenSecret.kt: the digest is
 * taken over the characters, not over the decoded bytes), and the secret's plain text
 * appears in no column of the row.
 *
 * Pins: TokenStore.kt issueSession -> insert (the row stores `secret.hash()`), TokenSecret.kt
 * hash() (SHA-256, US-ASCII text, 256 random bits of input).
 *
 * Named planted break this must go red on: issueSession hashes the DECODED base64url bytes
 * instead of the 43 characters - the exact failure mode TokenSecret.kt warns about. (Storing
 * the plain text itself would die on the schema CHECK length(token_hash) = 32 before any
 * assert could speak; the decoded-bytes break is the surgical red, and this test catches it.)
 */
internal class TokenStoredHashOnlyTest : TempDatabaseTest() {

    private class RawTokenRow(val hash: ByteArray, val kind: String?, val scope: String?, val label: String?)

    private fun rawRow(temp: TempDatabase, accountId: Long): RawTokenRow = inTransaction(temp) { connection ->
        connection.prepareStatement(
            "SELECT token_hash, kind, scope, label FROM tokens WHERE account_id = ?",
        ).use { statement ->
            statement.setLong(1, accountId)
            statement.executeQuery().use { rows ->
                assertTrue("sync-api: control: the issued token row must exist", rows.next())
                RawTokenRow(rows.getBytes(1), rows.getString(2), rows.getString(3), rows.getString(4))
            }
        }
    }

    @Test
    fun `the tokens row stores the SHA-256 of the secret text and never the text itself`() {
        val temp = openTemp()
        val accountId = TokenFixtures.register(temp, "alice", 1).accountId
        val store = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val issued = TokenFixtures.issuedOf(runBlocking { store.issueSession(accountId) })
        val secretText = issued.secret.reveal()

        // Control: a hash and the plain text could never be confused (32 bytes vs 43 chars);
        // if this control fails the test proves nothing.
        assertEquals(
            "sync-api: control: the fixture must issue the 43-character token text",
            TokenSecret.TEXT_LENGTH,
            secretText.length,
        )

        val row = rawRow(temp, accountId)

        // The stored value is exactly SHA-256 over the 43 characters, per TokenSecret.hash().
        assertArrayEquals(
            "the tokens row must hold SHA-256 of the secret text (hash over the characters)",
            MessageDigest.getInstance("SHA-256").digest(secretText.toByteArray(Charsets.US_ASCII)),
            row.hash,
        )
        assertEquals("the stored hash must be 32 bytes", 32, row.hash.size)

        // The plain text appears in no column of the row.
        val columns = listOf(row.kind, row.scope, row.label)
        for (column in columns) {
            if (column != null) {
                assertFalse(
                    "no tokens column may carry the secret's plain text",
                    column.contains(secretText),
                )
            }
        }
        // And, the whole way round: the hash bytes are not the text bytes.
        assertFalse(
            "the stored value must not be the secret text itself",
            row.hash.contentEquals(secretText.toByteArray(Charsets.US_ASCII)),
        )
    }
}
