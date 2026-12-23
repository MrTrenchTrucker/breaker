package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import dev.breaker.dictation.seal.SealedBox
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import dev.breaker.shared.api.sync.SyncBodyCodec
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The whole server path of the sealed copy on the shared vector row: a stub service answers, the
// real forwarder, queue worker, job store and sealer carry the job, and the outbox box is opened
// with the recipient key. The tests after it cover the callback that wakes the forward.
internal class SealedCopyRealPathTest : TempDatabaseTest() {

    private val accountId = 7L

    /** The vector file, found by walking up from the module folder to the repository root. */
    private fun vectorText(): String {
        var folder: File? = File("").absoluteFile
        while (folder != null && !File(folder, "settings.gradle.kts").isFile) {
            folder = folder.parentFile
        }
        val root = folder ?: error("whisper-server: no folder with settings.gradle.kts at or above the test folder")
        val file = File(root, "shared/modules/api-contracts/examples/sealed_copy_vector.json")
        assertTrue("whisper-server: the sealed copy vector file must exist: ${file.path}", file.isFile)
        return file.readText()
    }

    /** One string field of the row. Its only escapes are a backslash before a quote or a backslash. */
    private fun field(text: String, name: String): String {
        val key = text.indexOf("\"" + name + "\"")
        assertTrue("whisper-server: the vector file has no field $name", key >= 0)
        var index = text.indexOf('"', text.indexOf(':', key) + 1) + 1
        val value = StringBuilder()
        while (index < text.length && text[index] != '"') {
            if (text[index] == '\\') {
                index += 1
                assertTrue("whisper-server: an escape this reader does not decode in $name", text[index] == '"' || text[index] == '\\')
            }
            value.append(text[index])
            index += 1
        }
        assertTrue("whisper-server: the field $name is not closed", index < text.length)
        return value.toString()
    }

    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { i -> text.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    @Test
    fun `the real path seals exactly the vector body and leaves the agent result as it is`() {
        val vector = vectorText()
        val answer = field(vector, "service_answer_utf8").toByteArray(Charsets.UTF_8)
        val keyText = Base64.getEncoder().encodeToString(hex(field(vector, "recipient_public_hex")))
        val queuedAt = Instant.ofEpochMilli(SyncBodyCodec.parseCreatedAt(field(vector, "created_at_utf8")))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            exchange.requestBody.readBytes()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        server.start()
        try {
            val temp = openTemp()
            WorkerFixtures.runBounded {
                val store = JobFixtures.store(temp, MutableClock(queuedAt))
                val forwarder = HttpTranscriptionForwarder(
                    DownstreamConfig(baseUrl = "http://127.0.0.1:${server.address.port}", requestTimeout = Duration.ofSeconds(5)),
                )
                val atCallback = ArrayList<Pair<Int, String>>()
                var jobId = 0L
                val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = BoxResultSealer(), onSealedCopyStored = {
                    // Read from a second lane: what is visible here is what the forward can read.
                    runBlocking {
                        atCallback.add(Pair(SealedOutbox(temp.db).count(), WorkerFixtures.rawJob(temp.db, jobId).status))
                    }
                })
                jobId = store.enqueue(accountId, JobFixtures.audio(1), null, keyText)

                assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

                assertEquals(
                    "whisper-server: the agent result",
                    field(vector, "agent_result_utf8"),
                    WorkerFixtures.rawJob(temp.db, jobId).result,
                )
                val rows = SealedOutbox(temp.db).oldest(10)
                assertEquals("whisper-server: exactly one outbox row", 1, rows.size)
                val opened = SealedBox().open(
                    Base64.getDecoder().decode(rows[0].copy.sealedB64),
                    hex(field(vector, "recipient_private_hex")),
                )
                assertArrayEquals(
                    "whisper-server: the copy opens to the vector body",
                    field(vector, "plain_utf8").toByteArray(Charsets.UTF_8),
                    opened,
                )
                assertEquals("whisper-server: the callback ran once, after the row", listOf(Pair(1, "done")), atCallback)
            }
        } finally {
            server.stop(0)
        }
    }

    private fun publicKeyText(): String {
        val encoded = KeyPairGenerator.getInstance("X25519").generateKeyPair().public.encoded
        return Base64.getEncoder().encodeToString(encoded.copyOfRange(encoded.size - 32, encoded.size))
    }

    private class RecordingSealer : ResultSealer {
        val plaintexts = ArrayList<String>()

        override fun sealFor(accountId: Long, keyText: String, result: String): SealedCopy? {
            plaintexts.add(result)
            return SealedCopy(UUID(1L, 1L).toString(), accountId, "Zm9v".repeat(17))
        }
    }

    @Test
    fun `a success with no text member seals its result as the text of a valid body`() = WorkerFixtures.runBounded {
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))
        val sealer = RecordingSealer()
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success("opaque"))
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = sealer)
        store.enqueue(accountId, JobFixtures.audio(1), null, publicKeyText())

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        val body = SyncBodyCodec.decodeStrictServerBody(sealer.plaintexts.single().toByteArray(Charsets.UTF_8))
        assertEquals("whisper-server: the text", "opaque", body.text)
        assertEquals("whisper-server: the duration", 0L, body.durationMs)
        assertEquals("whisper-server: the queueing time of the job", JobFixtures.START.toEpochMilli(), body.createdAtMs)
    }

    @Test
    fun `the callback does not run for a job with no copy`() = WorkerFixtures.runBounded {
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))
        var calls = 0
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success("opaque"))
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = BoxResultSealer(), onSealedCopyStored = { calls += 1 })
        store.enqueue(accountId, JobFixtures.audio(1))

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        assertEquals("whisper-server: no callback without a copy", 0, calls)
    }

    @Test
    fun `a text too long for a copy gives the agent its whole answer`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        var calls = 0
        // The text alone is at the limit, so the body around it is above it.
        val tooLong: ForwardStep = { _ -> ForwardOutcome.Success("agent-answer", "a".repeat(SEALED_PLAINTEXT_MAX_BYTES), 1L) }
        val forwarder = ScriptedForwarder(fallback = tooLong)
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = BoxResultSealer(), onSealedCopyStored = { calls += 1 })
        val id = store.enqueue(accountId, JobFixtures.audio(1), null, publicKeyText())

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        assertEquals("whisper-server: the job is done", "done", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: the agent result", "agent-answer", WorkerFixtures.rawJob(temp.db, id).result)
        assertEquals("whisper-server: no copy", 0, SealedOutbox(temp.db).count())
        assertEquals("whisper-server: no callback without a copy", 0, calls)
    }

    @Test
    fun `a callback that throws leaves the job done with its copy`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success("opaque"))
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = RecordingSealer(), onSealedCopyStored = {
            throw IllegalStateException("callback")
        })
        val id = store.enqueue(accountId, JobFixtures.audio(1), null, publicKeyText())

        assertTrue("whisper-server: the worker must go on", worker.runOnce())

        assertEquals("whisper-server: the job stays done", "done", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: the copy stays", 1, SealedOutbox(temp.db).count())
    }

    @Test
    fun `a body that cannot be built is one line with the class name and the job ends done without a copy`() {
        val lines = ArrayList<String>()
        val logger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                lines.add(record.message ?: "")
            }

            override fun flush() {}

            override fun close() {}
        }
        logger.addHandler(handler)
        try {
            WorkerFixtures.runBounded {
                val temp = openTemp()
                // One millisecond past the last time the body can write.
                val store = JobFixtures.store(temp, MutableClock(Instant.ofEpochMilli(253_402_300_800_000L)))
                val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success("opaque"))
                val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = RecordingSealer())
                val id = store.enqueue(accountId, JobFixtures.audio(1), null, publicKeyText())

                assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

                assertEquals("whisper-server: the job ends done", "done", WorkerFixtures.rawJob(temp.db, id).status)
                assertEquals("whisper-server: no copy", 0, SealedOutbox(temp.db).count())
            }
        } finally {
            logger.removeHandler(handler)
        }
        assertEquals("whisper-server: one line", listOf("sealed copy failed (SyncBodyException)"), lines)
    }
}
