package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.SealedOutbox
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The intake answers with a body that holds a marker. The hand-off must discard it, and the forward loop
// must never write it. This test uses the default log sink of the loop (no injected lambda), so the lines
// it checks are the lines the module really writes: they are captured on the logger the default sink uses.
internal class SealedForwardAnswerBodyLogTest : TempDatabaseTest() {

    private val intakePath = "/internal/v1/pending-sealed"
    private val serviceKey = "svc-key-answer-check"
    private val marker = "answer-body-marker-7f3"
    private val createdAt = 1_700_000_000_000L
    private val retentionMs = 86_400_000L
    private val retryMs = 30_000L

    private lateinit var server: HttpServer
    private val requests = AtomicInteger(0)

    /** Records every line the default sink writes; the handler is attached for one pass only. */
    private class LineSink : Handler() {
        val lines = ArrayList<String>()

        init {
            level = Level.ALL
        }

        override fun publish(record: LogRecord) {
            lines.add(record.message ?: "")
        }

        override fun flush() {}

        override fun close() {}
    }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(intakePath) { exchange ->
            requests.incrementAndGet()
            exchange.requestBody.readBytes()
            val bytes = "{\"status\":\"$marker\"}".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(201, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    /** What one pass left on the two loggers: the result, the lines of the default sink's logger, and the lines of the hand-off class's logger. */
    private class Capture(val result: PassResult, val sinkLines: List<String>, val handOffLines: List<String>)

    /** One pass of a loop built with the default log sink, against the local intake. */
    private fun passWithDefaultSink(): Capture {
        val temp = openTemp()
        val sinkLogger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")
        val handOffLogger = Logger.getLogger("dev.breaker.server.whisper.worker.HttpSealedHandOff")
        val sink = LineSink()
        val handOffSink = LineSink()
        val savedSinkLevel = sinkLogger.level
        val savedSinkParentHandlers = sinkLogger.useParentHandlers
        val savedHandOffLevel = handOffLogger.level
        val savedHandOffParentHandlers = handOffLogger.useParentHandlers
        sinkLogger.addHandler(sink)
        sinkLogger.level = Level.ALL
        sinkLogger.useParentHandlers = false
        handOffLogger.addHandler(handOffSink)
        handOffLogger.level = Level.ALL
        handOffLogger.useParentHandlers = false
        try {
            val result = runBlocking {
                SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)
                val handOff = HttpSealedHandOff("http://127.0.0.1:${server.address.port}", serviceKey)
                val loop = SealedForwardLoop(
                    SealedOutbox(temp.db),
                    handOff,
                    { createdAt + 1_000L },
                    retentionMs,
                    retryMs,
                )
                loop.passOnce()
            }
            return Capture(result, sink.lines, handOffSink.lines)
        } finally {
            sinkLogger.removeHandler(sink)
            sinkLogger.level = savedSinkLevel
            sinkLogger.useParentHandlers = savedSinkParentHandlers
            handOffLogger.removeHandler(handOffSink)
            handOffLogger.level = savedHandOffLevel
            handOffLogger.useParentHandlers = savedHandOffParentHandlers
        }
    }

    @Test
    fun `a marker in the answer body never reaches the forward loop's default log sink or the logger named for the hand-off class`() {
        val capture = passWithDefaultSink()

        assertEquals("whisper-server: the intake must be asked once", 1, requests.get())
        assertEquals("whisper-server: the copy must be delivered on the 201 answer", 1, capture.result.sent)
        for (line in capture.sinkLines + capture.handOffLines) {
            assertFalse("whisper-server: no captured log line may hold the answer body marker: $line", line.contains(marker))
        }
        assertEquals(
            "whisper-server: the default sink must see the count line only",
            listOf("sealed forward: sent 1, kept 0, dropped 0"),
            capture.sinkLines,
        )
        assertEquals(
            "whisper-server: the logger named for the hand-off class must record nothing",
            emptyList<String>(),
            capture.handOffLines,
        )
        assertTrue("whisper-server: the pass must end clean", capture.result.ended == PassEnd.CLEAN)
    }
}
