package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.sql.Connection
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class SealTargetKeyTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)
    private val canonicalKey: String = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
    private val nonCanonicalKey: String = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh9="
    private val lengthMessage = "whisper-server: the seal target must be a 44-character base64 key"
    private val canonicalMessage = "whisper-server: the seal target must be the canonical base64 of 32 bytes"

    private suspend fun <T> raw(temp: TempDatabase, block: (Connection) -> T): T = temp.db.transaction(block)

    private suspend fun rowCount(temp: TempDatabase, table: String): Long =
        raw(temp) { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM $table").single() }

    @Test
    fun `isCanonical accepts the standard base64 text of the 32 bytes 00 to 1f`() {
        val bytes = ByteArray(32) { it.toByte() }
        assertTrue("whisper-server: the fixture text is the encoding of 00 to 1f", canonicalKey == Base64.getEncoder().encodeToString(bytes))
        assertTrue("whisper-server: the canonical 32-byte key must be accepted", SealTargetKey.isCanonical(canonicalKey))
    }

    @Test
    fun `isCanonical refuses a 44-character text that decodes to the same 32 bytes but encodes differently`() {
        assertTrue(
            "whisper-server: the non-canonical text must decode to the same 32 bytes",
            Base64.getDecoder().decode(nonCanonicalKey).contentEquals(Base64.getDecoder().decode(canonicalKey)),
        )
        assertFalse("whisper-server: a non-canonical 44-character text must not be canonical", SealTargetKey.isCanonical(nonCanonicalKey))
    }

    @Test
    fun `isCanonical refuses 43 characters, 45 characters, the empty text and text that is not base64`() {
        assertFalse("whisper-server: 43 characters must not be canonical", SealTargetKey.isCanonical("A".repeat(43)))
        assertFalse("whisper-server: 45 characters must not be canonical", SealTargetKey.isCanonical("A".repeat(45)))
        assertFalse("whisper-server: the empty text must not be canonical", SealTargetKey.isCanonical(""))
        assertFalse("whisper-server: text that is not base64 must not be canonical", SealTargetKey.isCanonical("not base64 at all!"))
    }

    @Test
    fun `isCanonicalKey refuses a 31-byte and a 33-byte key whose own encoding is the text`() {
        for (size in listOf(31, 33)) {
            val keyBytes = ByteArray(size) { 1 }
            val keyText = Base64.getEncoder().encodeToString(keyBytes)
            assertFalse("whisper-server: a $size-byte key must not be canonical", SealTargetKey.isCanonicalKey(keyBytes, keyText))
        }
    }

    @Test
    fun `isCanonicalKey accepts 32 bytes with their own encoding and refuses them with other text`() {
        val keyBytes = ByteArray(32) { it.toByte() }
        assertTrue(
            "whisper-server: 32 bytes with their own encoding must be canonical",
            SealTargetKey.isCanonicalKey(keyBytes, Base64.getEncoder().encodeToString(keyBytes)),
        )
        assertFalse("whisper-server: 32 bytes with other text must not be canonical", SealTargetKey.isCanonicalKey(keyBytes, nonCanonicalKey))
    }

    @Test
    fun `a canonical seal target given at enqueue is read back by sealTarget`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = store.enqueue(1L, JobFixtures.audio(1), null, canonicalKey)

            assertTrue("whisper-server: the canonical seal target read back", canonicalKey == store.sealTarget(id))
        }
    }

    @Test
    fun `a non-canonical 44-character seal target is refused with the canonical message and leaves no row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("a non-canonical seal target of 44 characters") {
                store.enqueue(1L, JobFixtures.audio(1), null, nonCanonicalKey)
            }

            assertEquals("whisper-server: the canonical refusal message", canonicalMessage, failure.message)
            assertEquals("whisper-server: a refused enqueue must leave no job row", 0L, rowCount(temp, "jobs"))
            assertEquals("whisper-server: a refused enqueue must leave no target row", 0L, rowCount(temp, "job_seal_targets"))

            val notBase64Failure = TestDatabases.expectFailure<IllegalArgumentException>("a 44-character seal target that is not base64") {
                store.enqueue(1L, JobFixtures.audio(1), null, "!".repeat(44))
            }

            assertEquals("whisper-server: the canonical refusal message for text that is not base64", canonicalMessage, notBase64Failure.message)
            assertEquals("whisper-server: a refused enqueue of text that is not base64 must leave no job row", 0L, rowCount(temp, "jobs"))
        }
    }

    @Test
    fun `a seal target of 43 or 45 characters is refused with the length message, which comes first`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            for (bad in listOf("A".repeat(43), "A".repeat(45))) {
                val failure = TestDatabases.expectFailure<IllegalArgumentException>("a seal target of ${bad.length} characters") {
                    store.enqueue(1L, JobFixtures.audio(1), null, bad)
                }
                assertEquals("whisper-server: the length refusal message", lengthMessage, failure.message)
            }

            assertEquals("whisper-server: a refused enqueue must leave no job row", 0L, rowCount(temp, "jobs"))
        }
    }

    @Test
    fun `a null seal target is accepted and stores no target row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = store.enqueue(1L, JobFixtures.audio(1), null, null)

            assertNull("whisper-server: a job enqueued with a null target has no seal target", store.sealTarget(id))
            assertEquals("whisper-server: no target row for a null target", 0L, rowCount(temp, "job_seal_targets"))
        }
    }

    @Test
    fun `the canonical refusal message contains the word canonical and never the key text`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("the refusal of a non-canonical key") {
                store.enqueue(1L, JobFixtures.audio(1), null, nonCanonicalKey)
            }
            val message: String = failure.message ?: ""

            assertTrue("whisper-server: the refusal must name the canonical rule", message.contains("canonical"))
            assertFalse("whisper-server: the refusal must never hold the key text", message.contains(nonCanonicalKey))
        }
    }
}
