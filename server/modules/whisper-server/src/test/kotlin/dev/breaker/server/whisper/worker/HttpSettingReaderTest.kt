package dev.breaker.server.whisper.worker

import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The question to sync-api on a real connection: two good answers, and everything else is no answer. */
internal class HttpSettingReaderTest {

    private val held = CountDownLatch(1)
    private val syncApi = LoopbackService { LoopbackAnswer(200, NOTHING) }
    private val reader = readerOf(syncApi.baseUrl)

    @After
    fun close() {
        held.countDown()
        syncApi.close()
    }

    private fun readerOf(baseUrl: String): HttpSettingReader = HttpSettingReader(baseUrl, "service-key")

    private fun read(from: HttpSettingReader = reader): StoredSetting = runBlocking {
        withTimeout(30_000L) { from.read() }
    }

    private fun readBody(body: String): StoredSetting {
        syncApi.answer = { LoopbackAnswer(200, body) }
        return read()
    }

    private fun assertNoAnswer(what: String, setting: StoredSetting) =
        assertSame("whisper-server: $what must be no answer, was $setting", StoredSetting.NoAnswer, setting)

    @Test
    fun `nothing saved is read and the question carries the service key`() {
        assertSame(StoredSetting.NothingSaved, readBody(NOTHING))

        val asked = syncApi.requests.single()
        assertEquals("GET", asked.method)
        assertEquals("/internal/v1/transcription-service", asked.path)
        assertEquals("service-key", asked.header("X-service-key"))
    }

    @Test
    fun `a trailing slash on the sync-api address is trimmed`() {
        assertSame(StoredSetting.NothingSaved, read(readerOf(syncApi.baseUrl + "/")))
        assertEquals(listOf("/internal/v1/transcription-service"), syncApi.paths())
    }

    @Test
    fun `a saved service is read with its switch and its key`() {
        val on = readBody(" {\"saved\":true, \"base_url\":\"http:\\/\\/a.example:9\",\"enabled\" : true ,\"api_key\":\"k\\u0041\\\"\"}\n")
        assertTrue("whisper-server: a saved service, was $on", on is StoredSetting.Saved)
        on as StoredSetting.Saved
        assertEquals("http://a.example:9", on.baseUrl)
        assertEquals(true, on.enabled)
        assertEquals("kA\"", on.apiKey)

        val off = readBody("{\"saved\":true,\"base_url\":\"http://a.example\",\"enabled\":false,\"api_key\":null}")
        assertTrue("whisper-server: a saved service, was $off", off is StoredSetting.Saved)
        off as StoredSetting.Saved
        assertEquals(false, off.enabled)
        assertNull(off.apiKey)
    }

    @Test
    fun `every other status is no answer whatever its body says`() {
        for (status in listOf(201, 302, 400, 401, 403, 404, 500, 503)) {
            syncApi.answer = { LoopbackAnswer(status, NOTHING) }
            assertNoAnswer("status $status", read())
        }
    }

    @Test
    fun `a body that is not one whole setting is no answer`() {
        val bodies = listOf(
            "", "null", "false", "[]", "rubbish", "<html></html>", "{}", "{\"saved\":false", "{\"saved\":false}}", "{\"saved\":false} x",
            "{\"saved\":\"false\"}", "{\"saved\":0}", "{\"saved\":null}", "{\"other\":{\"saved\":false}}",
            "{\"saved\":true}",
            "{\"saved\":true,\"enabled\":true,\"api_key\":null}",
            "{\"saved\":true,\"base_url\":\"\",\"enabled\":true,\"api_key\":null}",
            "{\"saved\":true,\"base_url\":null,\"enabled\":true,\"api_key\":null}",
            "{\"saved\":true,\"base_url\":\"http://a.example\",\"api_key\":null}",
            "{\"saved\":true,\"base_url\":\"http://a.example\",\"enabled\":\"true\",\"api_key\":null}",
            "{\"saved\":true,\"base_url\":\"http://a.example\",\"enabled\":true}",
            "{\"saved\":true,\"base_url\":\"http://a.example\",\"enabled\":true,\"api_key\":7}",
        )
        for (body in bodies) assertNoAnswer("the body '$body'", readBody(body))
    }

    @Test
    fun `a body of 16384 bytes is read and one byte more is no answer`() {
        assertSame(StoredSetting.NothingSaved, readBody(NOTHING.padEnd(16_384)))
        assertNoAnswer("a body over the cap", readBody(NOTHING.padEnd(16_385)))
    }

    @Test
    fun `an answer that does not come and a body that does not end are no answer within the time limit`() {
        for (withHeaders in listOf(false, true)) {
            val latch = CountDownLatch(1)
            val answer = LoopbackAnswer(200, NOTHING, holdBefore = latch.takeIf { !withHeaders }, holdBody = latch.takeIf { withHeaders })
            LoopbackService { answer }.use { slow ->
                val startNanos = System.nanoTime()
                assertNoAnswer("a held answer", read(readerOf(slow.baseUrl)))
                val seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0
                // Closing the service waits for the thread that holds the answer.
                latch.countDown()

                assertEquals("whisper-server: the question did arrive", 1, slow.requests.size)
                // The limit is two seconds; the fake holds for twenty.
                assertTrue("whisper-server: the wait must be bounded, was $seconds s", seconds < 8.0)
            }
        }
    }

    @Test
    fun `nothing listening is no answer`() {
        val port = ServerSocket(0).use { it.localPort }
        assertNoAnswer("a refused connection", read(readerOf("http://127.0.0.1:$port")))
    }

    @Test
    fun `a redirect is no answer and its target is never asked`() {
        LoopbackService { LoopbackAnswer(200, NOTHING) }.use { other ->
            syncApi.answer = { LoopbackAnswer(302, headers = mapOf("Location" to other.baseUrl + "/internal/v1/transcription-service")) }

            assertNoAnswer("a redirect", read())

            assertEquals("whisper-server: the service key must not go to another address", emptyList<String>(), other.paths())
        }
    }

    @Test
    fun `a stop of the caller is passed on and is not an answer`(): Unit = runBlocking {
        withTimeout(30_000L) {
            syncApi.answer = { LoopbackAnswer(200, NOTHING, holdBefore = held) }
            var answered: StoredSetting? = null
            val job = launch(Dispatchers.Default) { answered = reader.read() }
            while (syncApi.requests.isEmpty()) delay(10)
            job.cancel()
            job.join()
            assertNull("whisper-server: a stopped question gives no setting", answered)
            assertTrue("whisper-server: the job ends cancelled", job.isCancelled)
        }
    }

    @Test
    fun `a blank address and a blank key are refused when the reader is made`() {
        assertThrows(IllegalArgumentException::class.java) { HttpSettingReader(" ", "service-key") }
        assertThrows(IllegalArgumentException::class.java) { HttpSettingReader("http://sync.example", " ") }
    }

    private companion object {
        const val NOTHING = "{\"saved\":false}"
    }
}
