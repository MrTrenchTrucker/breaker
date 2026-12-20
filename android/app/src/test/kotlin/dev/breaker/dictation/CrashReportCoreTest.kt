package dev.breaker.dictation

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure part of the crash reporter, run on the JVM with fake sinks and a fake previous handler. */
class CrashReportCoreTest {

    private val at: Instant = Instant.parse("2026-12-19T02:30:00Z")

    /** Runs a block on its own daemon thread and waits at most the bound, the same contract as the host's bounded run. */
    private val bounded: (() -> Unit, Long) -> Unit = { block, timeoutMillis ->
        val worker = Thread(Runnable { block() }, "test-bounded")
        worker.isDaemon = true
        worker.start()
        worker.join(timeoutMillis)
    }

    private fun info(): CrashDeviceInfo = CrashDeviceInfo(
        processName = "dev.breaker.dictation",
        appVersionName = "0.1.0-debug-25d",
        appVersionCode = 26L,
        manufacturer = "TestMaker",
        model = "TestModel",
        device = "testdev",
        sdkInt = 37,
        release = "17",
        abis = listOf("arm64-v8a"),
        availMemBytes = 111L,
        totalMemBytes = 222L,
        lowMemory = false,
        pageSizeBytes = 16384L,
    )

    private fun handler(sinks: List<CrashSink>, boundMillis: Long = 3_000L): CrashHandler =
        CrashHandler(sinks, { info() }, { at }, bounded, boundMillis)

    /** A sink that keeps each file it is given, and the order of calls in [events] when one is given. */
    private class Recording(private val ok: Boolean = true, private val events: MutableList<String>? = null) : CrashSink {
        val files: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
        override fun write(fileName: String, text: String): Boolean {
            events?.add("sink:$fileName")
            files.add(fileName to text)
            return ok
        }
    }

    /** A sink that always throws. */
    private class Throwing : CrashSink {
        override fun write(fileName: String, text: String): Boolean = throw IllegalStateException("sink down")
    }

    /** A sink that never returns until the latch is released. */
    private class Hanging(private val latch: CountDownLatch) : CrashSink {
        override fun write(fileName: String, text: String): Boolean {
            latch.await()
            return true
        }
    }

    /** The handler installed before the reporter; it records each call in [events]. */
    private class Previous(private val events: MutableList<String>) {
        val calls: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())
        fun chain(error: Throwable) {
            calls.add(error)
            events.add("previous")
        }
    }

    /** A throwable whose toString and message both refuse to answer. */
    private class Hostile : RuntimeException("hostile") {
        override fun toString(): String = throw IllegalStateException("toString refused")
        override val message: String?
            get() = throw IllegalStateException("message refused")
    }

    /** An exit marker held in memory. */
    private class MemoryMarker(var value: Long) : ExitMarker {
        override fun read(): Long = value
        override fun write(value: Long): Boolean {
            this.value = value
            return true
        }
    }

    private fun record(timestamp: Long, trace: InputStream? = null): ExitRecord = ExitRecord(
        reason = 4,
        reasonName = "REASON_CRASH",
        status = 1,
        importance = 125,
        description = null,
        timestampMillis = timestamp,
        pssKb = 1L,
        rssKb = 2L,
        trace = trace,
    )

    @Test
    fun `a thrown exception reaches the sink with its stack and the device information`() {
        val sink = Recording()
        handler(listOf(sink)).handle("main-test", IllegalStateException("boom-test")) { }

        assertEquals(1, sink.files.size)
        val (name, text) = sink.files[0]
        assertEquals("crash-20261219-023000.txt", name)
        assertTrue(text.startsWith("Breaker crash report\n"))
        assertTrue(text.contains("java.lang.IllegalStateException: boom-test"))
        assertTrue("the stack names this test class", text.contains("CrashReportCoreTest"))
        assertTrue(text.contains("manufacturer: TestMaker"))
        assertTrue(text.contains("sdk_int: 37"))
        assertTrue(text.contains("app_version_code: 26"))
        assertTrue(text.contains("page_size_bytes: 16384"))
    }

    @Test
    fun `the previous default handler is called once, after the sink has written`() {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val sink = Recording(events = events)
        val previous = Previous(events)
        val error = RuntimeException("chain")

        handler(listOf(sink)).handle("main-test", error) { previous.chain(error) }

        assertEquals(listOf("sink:crash-20261219-023000.txt", "previous"), events.toList())
        assertEquals(1, previous.calls.size)
        assertTrue(previous.calls[0] === error)
    }

    @Test
    fun `a sink that throws does not stop the other sink and does not propagate`() {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val good = Recording()
        val previous = Previous(events)
        val error = RuntimeException("x")

        handler(listOf(Throwing(), good)).handle("main-test", error) { previous.chain(error) }

        assertEquals(1, good.files.size)
        assertEquals(1, previous.calls.size)
    }

    @Test
    fun `a formatter failure writes the device information and chains the previous handler`() {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val sink = Recording()
        val previous = Previous(events)
        val error = Hostile()

        handler(listOf(sink)).handle("main-test", error) { previous.chain(error) }

        assertEquals(1, sink.files.size)
        val text = sink.files[0].second
        assertTrue(text.contains("manufacturer: TestMaker"))
        assertTrue("the failure is named in place of the stack", text.contains("unreadable"))
        assertTrue("the thrown type is named", text.contains("Hostile"))
        assertEquals(1, previous.calls.size)
    }

    @Test
    fun `a sink that never returns is abandoned after the bound and the previous handler runs`() {
        val latch = CountDownLatch(1)
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val previous = Previous(events)
        val error = RuntimeException("hang")
        val started = System.nanoTime()

        handler(listOf(Hanging(latch)), 200L).handle("main-test", error) { previous.chain(error) }

        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        latch.countDown()
        assertEquals(1, previous.calls.size)
        assertTrue("the wait is bounded, it took $elapsedMs ms", elapsedMs < 5_000L)
    }

    @Test
    fun `the exit reasons file lists each record and truncates a native trace at the trace limit`() {
        val head = "A".repeat(CrashText.TRACE_LIMIT_BYTES)
        val nativeTrace = ByteArrayInputStream((head + "Z".repeat(100)).toByteArray(Charsets.UTF_8))
        val records = listOf(
            ExitRecord(
                reason = 5,
                reasonName = "REASON_CRASH_NATIVE",
                status = 11,
                importance = 100,
                description = "native crash",
                timestampMillis = 1_000L,
                pssKb = 4096L,
                rssKb = 8192L,
                trace = nativeTrace,
            ),
            record(900L),
        )
        val sink = Recording()

        val written = ExitReasonWriter(listOf(sink), MemoryMarker(0L), { at }).writeNew(records)

        assertEquals(1, written)
        assertEquals(1, sink.files.size)
        assertEquals("exit-reasons-20261219-023000.txt", sink.files[0].first)
        val text = sink.files[0].second
        assertTrue(text.startsWith("Breaker crash report"))
        assertTrue(text.contains("reason: 5 REASON_CRASH_NATIVE"))
        assertTrue(text.contains("timestamp_ms: 1000"))
        assertTrue(text.contains("pss_kb: 4096"))
        assertTrue(text.contains("status: 11"))
        assertTrue(text.contains("importance: 100"))
        assertTrue(text.contains("[trace truncated at 65536 bytes]"))
        assertFalse("no byte past the limit is written", text.substringAfter("trace:\n").contains('Z'))
        assertTrue("the file stays near the limit", text.length < CrashText.TRACE_LIMIT_BYTES + 4_000)
    }

    @Test
    fun `a record written by an earlier call is not written again`() {
        val marker = MemoryMarker(0L)
        val sink = Recording()
        val writer = ExitReasonWriter(listOf(sink), marker, { at })

        assertEquals(1, writer.writeNew(listOf(record(500L))))
        assertEquals(500L, marker.value)
        assertEquals(0, writer.writeNew(listOf(record(500L))))
        assertEquals(1, sink.files.size)
        assertEquals(1, writer.writeNew(listOf(record(700L))))
        assertEquals(2, sink.files.size)
    }
}
