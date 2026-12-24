package dev.breaker.server.syncapi.status

import com.sun.net.httpserver.HttpServer
import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.admin.ForwarderState
import dev.breaker.server.syncapi.admin.probeForwarder
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SPEECH_DOWN =
    """{"services":[{"name":"sync-api","up":true},{"name":"whisper-server","up":true},{"name":"speech-service","up":false,"reason":"not_reachable"}]}"""

/**
 * The app gives up on `GET /v1/status` after 5 seconds, so a speech service that hangs must not hold the answer. It is
 * listed as down then: the app reads an answer without a down entry as "all services are up".
 */
internal class StatusSpeechWaitTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var tokens: TokenStore
    private lateinit var auth: String
    private val asked = AtomicInteger(0)

    @Before
    fun setUp() {
        temp = openTemp()
        tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val admin = TokenFixtures.register(temp, "alice", 1)
        auth = "Bearer " + TokenFixtures.issuedOf(runBlocking { tokens.issueSession(admin.accountId) }).secret.reveal()
    }

    private fun withRoute(speech: suspend (String) -> ForwarderState, block: suspend ApplicationTestBuilder.() -> Unit) {
        val whisper = StatusProbe("http://whisper.test/health", { true }, AccountFixtures.fixedClock)
        val forwarder = ForwarderStatus("http://whisper.test/health/forwarder", speech, AccountFixtures.fixedClock)
        testApplication {
            application { routing { statusRoute(tokens, whisper, forwarder) } }
            // Starts the application, so the times below hold no start-up. It is refused before anything is asked.
            assertEquals("sync-api: control", HttpStatusCode.Unauthorized, client.get("/v1/status").status)
            block()
        }
    }

    private suspend fun ApplicationTestBuilder.status(): String =
        client.get("/v1/status") { header("Authorization", auth) }.bodyAsText()

    private fun msSince(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000

    @Test
    fun `the wait is three seconds`() {
        assertEquals(3_000L, ForwarderStatus.WAIT_MS)
    }

    @Test(timeout = 30_000)
    fun `a question that never ends lists the speech service as down in time, and that answer is kept`() {
        withRoute({ if (asked.incrementAndGet() == 1) awaitCancellation() else ForwarderState.REACHABLE }) {
            val startedNs = System.nanoTime()
            assertEquals("sync-api: the answer", SPEECH_DOWN, status())
            val tookMs = msSince(startedNs)
            assertTrue("sync-api: inside the 5 seconds of the app, took $tookMs ms", tookMs < 5_000)
            assertEquals("sync-api: the next request", SPEECH_DOWN, status())
        }
        assertEquals("sync-api: questions", 1, asked.get())
    }

    @Test(timeout = 30_000)
    fun `two callers that arrive together are both answered in time`() {
        withRoute({ asked.incrementAndGet(); awaitCancellation() }) {
            val startedNs = System.nanoTime()
            val answers = coroutineScope { listOf(async { status() }, async { status() }).awaitAll() }
            val tookMs = msSince(startedNs)
            assertEquals("sync-api: both answers", listOf(SPEECH_DOWN, SPEECH_DOWN), answers)
            assertTrue("sync-api: inside the 5 seconds of the app, took $tookMs ms", tookMs < 5_000)
        }
        assertEquals("sync-api: one question for both", 1, asked.get())
    }

    // The real check against a server that accepts and stays silent: the blocking send must end with its caller.
    @Test(timeout = 30_000)
    fun `the real check ends when its caller stops waiting`() {
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health/forwarder") { exchange ->
            release.await(20, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/health/forwarder"
            val startedNs = System.nanoTime()
            val state = runBlocking { withTimeoutOrNull(500L) { probeForwarder(url) } }
            val tookMs = msSince(startedNs)
            assertNull("sync-api: no state", state)
            assertTrue("sync-api: ended with its caller, took $tookMs ms", tookMs < 4_000)
        } finally {
            release.countDown()
            server.stop(0)
        }
    }
}
