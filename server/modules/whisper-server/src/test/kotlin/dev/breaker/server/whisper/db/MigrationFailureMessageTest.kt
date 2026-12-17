package dev.breaker.server.whisper.db

import java.sql.SQLException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The text of a [MigrationException] names the schema version that failed and never carries the text
 * of the statement that failed: no job text, no audio and no key material from the row it was writing.
 */
internal class MigrationFailureMessageTest : TempDatabaseTest() {

    private val version = Migrations.ALL.size + 1
    private val resultMarker = "migration-marker-result-text"
    private val keyMarker = "migration-marker-key-material"

    // The four marker audio bytes A5 5A C3 3C, in hex and in base64 (base64 of those bytes is pVrDPA==).
    private val audioHex = "A55AC33C"
    private val audioBase64 = "pVrDPA=="

    // Opens a file that is already at the last good version, with one extra step that fails.
    private fun failingOpen(failingStatement: String): MigrationException {
        val first = openTemp()
        first.closeKeepingFiles()
        return TestDatabases.expectFailure<MigrationException>("open with a failing version $version step") {
            SqliteDatabase.open(first.file.toString(), Migrations.ALL + Migration(version, listOf(failingStatement)))
        }
    }

    @Test
    fun `a failing step names its schema version and its message carries no job text or audio`() {
        // The row also carries the marker audio as base64 text, so a leaked statement shows in both encodings.
        val failure = failingOpen(
            "INSERT INTO jobs (owner_account_id, status, attempts, created_at_ms, result, audio) " +
                "VALUES (7, 'queued', 0, 0, '$resultMarker $audioBase64', X'$audioHex')",
        )

        val text = failure.message.orEmpty()
        assertTrue("whisper-server: the message must start with the module prefix, was: $text", text.startsWith("whisper-server:"))
        assertTrue("whisper-server: the message must name the failed schema version $version, was: $text", text.contains("schema version $version failed"))
        assertFalse("whisper-server: the message must not carry the result text, was: $text", text.contains(resultMarker))
        assertFalse("whisper-server: the message must not carry the audio bytes in hex, was: $text", text.contains(audioHex))
        assertFalse("whisper-server: the message must not carry the audio bytes in base64, was: $text", text.contains(audioBase64))
        assertFalse("whisper-server: the message must not carry the row's words, was: $text", text.contains("migration-marker"))
        assertNotNull("whisper-server: the SQL error must stay attached as the cause", failure.cause)
    }

    @Test
    fun `a failing step message carries no seal target key material`() {
        val failure = failingOpen("INSERT INTO job_seal_targets (job_id, box_pubkey) VALUES (1, '$keyMarker')")

        val text = failure.message.orEmpty()
        assertTrue("whisper-server: the message must start with the module prefix, was: $text", text.startsWith("whisper-server:"))
        assertTrue("whisper-server: the message must name the failed schema version $version, was: $text", text.contains("schema version $version failed"))
        assertTrue(
            "whisper-server: the failure must be a CHECK constraint failure (the 44 character key length), was: $text",
            text.contains("CHECK constraint failed"),
        )
        assertTrue("whisper-server: the cause must be the SQL error of the failing statement", failure.cause is SQLException)
        assertFalse("whisper-server: the message must not carry the key material, was: $text", text.contains(keyMarker))
    }
}
