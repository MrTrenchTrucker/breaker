package dev.breaker.server.whisper.worker

import dev.breaker.dictation.seal.SealRefused
import dev.breaker.dictation.seal.SealedBox
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.jobs.SealedOutbox
import dev.breaker.server.whisper.jobs.SealedOutboxRow
import java.security.KeyPairGenerator
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// The real BoxResultSealer between a real job row and a real outbox row, with the queue worker in the
// middle. The copy that lands in the outbox must open, with the owner's private key, to exactly the body of
// the job result, and the row must hold no plaintext. Every other test in the worker folder passes a fake sealer.
internal class SealedForwardRealSealerTest : TempDatabaseTest() {

    private val accountId = 7L
    private val result = "sealed-result-text"
    private val body = "{\"v\":1,\"text\":\"sealed-result-text\",\"source\":\"server\",\"model\":\"server\",\"duration_ms\":0," +
        "\"created_at\":\"2027-01-15T08:00:00.000Z\"}"

    /** A recipient key pair made at run time. [publicKeyText] is standard base64 of the 32 raw public bytes. */
    private class RecipientKeys(val publicKeyText: String, val privateKey: ByteArray)

    private fun recipientKeys(): RecipientKeys {
        val pair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val publicEncoded = pair.public.encoded
        val privateEncoded = pair.private.encoded
        assertTrue("whisper-server: the X25519 public key encoding must hold 32 raw bytes", publicEncoded.size >= 32)
        assertTrue("whisper-server: the X25519 private key encoding must hold 32 raw bytes", privateEncoded.size >= 32)
        val publicRaw = publicEncoded.copyOfRange(publicEncoded.size - 32, publicEncoded.size)
        val privateRaw = privateEncoded.copyOfRange(privateEncoded.size - 32, privateEncoded.size)
        return RecipientKeys(Base64.getEncoder().encodeToString(publicRaw), privateRaw)
    }

    /** What one job left behind: the stored result of the job and the outbox rows. */
    private class StoredRun(val jobResult: String?, val rows: List<SealedOutboxRow>)

    /** Enqueues one job sealed to [keys], lets the queue worker carry it with the real sealer, and reads both tables back. */
    private fun storedRunFor(keys: RecipientKeys): StoredRun {
        val temp = openTemp()
        var jobResult: String? = null
        var rows: List<SealedOutboxRow> = emptyList()
        WorkerFixtures.runBounded {
            val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
            val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(result))
            val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = BoxResultSealer())
            val id = store.enqueue(accountId, JobFixtures.audio(1), null, keys.publicKeyText)

            assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

            jobResult = WorkerFixtures.rawJob(temp.db, id).result
            rows = SealedOutbox(temp.db).oldest(10)
        }
        return StoredRun(jobResult, rows)
    }

    @Test
    fun `a job sealed by the real sealer stores an outbox text that opens to exactly the body of the job result`() {
        val keys = recipientKeys()
        val run = storedRunFor(keys)

        assertEquals("whisper-server: the job keeps its result", result, run.jobResult)
        assertEquals("whisper-server: exactly one outbox row", 1, run.rows.size)
        assertEquals("whisper-server: the outbox account id is the job owner", accountId, run.rows[0].copy.accountId)
        val box = Base64.getDecoder().decode(run.rows[0].copy.sealedB64)
        val opened: ByteArray? = try {
            SealedBox().open(box, keys.privateKey)
        } catch (refused: SealRefused) {
            null
        }
        assertTrue("whisper-server: the stored text must open with the owner's private key", opened != null)
        assertEquals(
            "whisper-server: the stored text must open to exactly the body of the job result",
            body,
            String(opened!!, Charsets.UTF_8),
        )
    }

    @Test
    fun `the stored outbox row holds neither the result text nor its plaintext bytes`() {
        val run = storedRunFor(recipientKeys())

        assertEquals("whisper-server: exactly one outbox row", 1, run.rows.size)
        val row = run.rows[0]
        val plaintext = result.toByteArray(Charsets.UTF_8)
        // The result's own base64 text holds only base64 characters (letters and digits here), so it can occur
        // in the row text when the plaintext is stored in base64 form. The result's hyphen cannot occur there.
        val plaintextBase64 = Base64.getEncoder().encodeToString(plaintext)
        assertFalse(
            "whisper-server: the sealed text must not hold the result in base64",
            row.copy.sealedB64.contains(plaintextBase64),
        )
        val box = Base64.getDecoder().decode(row.copy.sealedB64)
        assertFalse(
            "whisper-server: the stored bytes must not hold the plaintext bytes of the result",
            String(box, Charsets.ISO_8859_1).contains(String(plaintext, Charsets.ISO_8859_1)),
        )
    }
}
