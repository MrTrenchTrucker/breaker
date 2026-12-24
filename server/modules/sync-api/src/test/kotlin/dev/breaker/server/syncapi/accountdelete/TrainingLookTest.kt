package dev.breaker.server.syncapi.accountdelete

import com.sun.net.httpserver.HttpServer
import dev.breaker.server.syncapi.db.TempDatabaseTest
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.SocketException
import java.net.http.HttpConnectTimeoutException
import java.nio.channels.UnresolvedAddressException
import java.time.Duration
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val KEY = "test-service-key"
private const val PATH = "/internal/v1/account-erase"
private const val ERASED = """{"status":"erased"}"""
private const val REFUSAL =
    """{"error":"training_off","message":"Training is switched off, so recordings can not be removed. Switch it on, then delete."}"""

/**
 * Training said to be off and never used: the one try at its address. A real listener on the loopback address
 * where one can be made to behave so; else the connection is a stand-in that throws what the client throws.
 */
internal class TrainingLookTest : TempDatabaseTest() {

    private lateinit var rig: DeleteRig
    private var rootId = 0L
    private var targetId = 0L
    private lateinit var admin: String
    private lateinit var session: String
    private val servers = ArrayList<HttpServer>()

    @Before
    fun setUp() {
        rig = DeleteRig(openTemp())
        val ids = rig.seed()
        rootId = ids.first
        targetId = ids.second
        admin = rig.session(rootId)
        session = rig.session(targetId)
    }

    @After
    fun stop() {
        for (server in servers) server.stop(0)
    }

    private class Stub(val url: String, val requests: MutableList<String>)

    private fun stub(answer: (String) -> Int): Stub {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val requests: MutableList<String> = Collections.synchronizedList(ArrayList())
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            requests.add("${exchange.requestURI.path} ${exchange.requestHeaders.getFirst("X-Service-Key")} $body")
            val status = answer(body)
            val bytes = ERASED.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        servers.add(server)
        return Stub("http://127.0.0.1:${server.address.port}$PATH", requests)
    }

    private fun closedPortUrl(): String =
        "http://127.0.0.1:${ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }}$PATH"

    private fun never(url: String?, look: OneTry = TrainingTry(url, KEY)): AccountDeleter =
        rig.deleter(TrainingPart.NeverUsed(url), look = look)

    private fun request(gone: Boolean) = """$PATH $KEY {"account_id":$targetId,"gone":$gone}"""

    private fun delete(deleter: AccountDeleter) = runBlocking { deleter.delete(rootId, TARGET) }

    /** A try whose connection fails with [failure]; counts the tries. */
    private fun failing(failure: () -> Exception, tries: MutableList<Int>) =
        TrainingTry("http://training:8090$PATH", KEY, send = {
            tries.add(1)
            throw failure()
        })

    private fun goesOn(failure: () -> Exception) {
        val tries = ArrayList<Int>()
        assertEquals(DeleteOutcome.Deleted, delete(never("unused", failing(failure, tries))))
        assertEquals("nobody there is asked once in one delete", 1, tries.size)
    }

    @Test(timeout = 30_000)
    fun `a closed port is nobody and the delete goes on after one try`() {
        val tries = ArrayList<Int>()
        val real = TrainingTry(closedPortUrl(), KEY)
        val counted = OneTry { id, gone ->
            tries.add(1)
            real.tryErase(id, gone)
        }
        assertEquals(DeleteOutcome.Deleted, delete(never("unused", counted)))
        assertEquals(1, tries.size)
    }

    @Test(timeout = 30_000)
    fun `a connect that reaches its limit is nobody`() = goesOn {
        HttpConnectTimeoutException("HTTP connect timed out").apply { initCause(ConnectException("HTTP connect timed out")) }
    }

    @Test(timeout = 30_000)
    fun `no route to the host is nobody`() = goesOn {
        ConnectException("no route").apply { initCause(NoRouteToHostException("No route to host")) }
    }

    @Test(timeout = 30_000)
    fun `an unknown name is nobody`() = goesOn {
        ConnectException().apply { initCause(UnresolvedAddressException()) }
    }

    @Test(timeout = 30_000)
    fun `the real client finds nobody behind a name that does not exist`() {
        val found = runBlocking { TrainingTry("http://training.invalid:8090$PATH", KEY, whole = Duration.ofSeconds(10)).tryErase(targetId, false) }
        assertEquals(Tried.NOBODY, found)
    }

    @Test(timeout = 30_000)
    fun `a connection that breaks after it was made refuses the delete`() {
        for (failure in listOf(SocketException("Connection reset"), IOException("HTTP/1.1 header parser received no bytes"))) {
            val answer = runBlocking { failing({ failure }, ArrayList()).tryErase(targetId, false) }
            assertEquals("$failure", Tried.REFUSED, answer)
        }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 5000
            val closer = thread { server.accept().close() }
            val look = TrainingTry("http://127.0.0.1:${server.localPort}$PATH", KEY)
            assertEquals(Tried.REFUSED, runBlocking { look.tryErase(targetId, false) })
            closer.join(5000)
        }
    }

    @Test(timeout = 30_000)
    fun `a 200 lets the delete go on after one request and one for the second round`() {
        val stub = stub { 200 }
        assertEquals(DeleteOutcome.Deleted, delete(never(stub.url)))
        assertEquals(listOf(request(gone = false), request(gone = true)), stub.requests)
    }

    @Test(timeout = 30_000)
    fun `another status refuses after one request and ends no session`() {
        val stub = stub { 503 }
        assertEquals(409 to REFUSAL, rig.post(admin, deleteBody(TARGET), never(stub.url)))
        assertEquals(listOf(request(gone = false)), stub.requests)
        assertTrue(rig.live(session))
        assertTrue(rig.exists(TARGET))
        assertTrue(rig.speech.calls.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `a connection that gives no answer refuses inside about a second`() {
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { silent ->
            val start = System.nanoTime()
            assertEquals(DeleteOutcome.TrainingOff, delete(never("http://127.0.0.1:${silent.localPort}$PATH")))
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue("$millis ms", millis < 4000)
        }
        assertTrue(rig.live(session))
        assertTrue(rig.exists(TARGET))
    }

    @Test(timeout = 30_000)
    fun `without an address or a key it is refused and nothing is sent`() {
        assertEquals(DeleteOutcome.TrainingOff, delete(never(null)))
        val stub = stub { 200 }
        assertEquals(DeleteOutcome.TrainingOff, delete(never(stub.url, TrainingTry(stub.url, " "))))
        assertTrue(stub.requests.isEmpty())
        assertTrue(rig.live(session))
    }

    @Test(timeout = 30_000)
    fun `an https address is not tried and refuses`() {
        assertEquals(DeleteOutcome.TrainingOff, delete(never(closedPortUrl().replace("http:", "https:"))))
    }

    @Test(timeout = 30_000)
    fun `an account that may not be deleted is refused before any try`() {
        rig.admin("other", 5)
        val stub = stub { 200 }
        val outcome = runBlocking { never(stub.url).delete(rootId, "other") }
        assertEquals(DeleteOutcome.IsAdmin, outcome)
        assertTrue(stub.requests.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `a second round that is not answered with 200 stays owed until it is`() {
        var down = true
        val stub = stub { body -> if (down && body.endsWith("true}")) 503 else 200 }
        assertEquals(DeleteOutcome.Finishing, delete(never(stub.url)))
        runBlocking { never(stub.url).finishLeftovers() }
        assertEquals(listOf(targetId), rig.unfinished())
        down = false
        runBlocking { never(stub.url).finishLeftovers() }
        assertTrue(rig.unfinished().isEmpty())
        assertFalse(rig.exists(TARGET))
    }

    @Test(timeout = 30_000)
    fun `the server as it is run makes the one try`() {
        val stub = stub { 503 }
        val env = mapOf(
            "BREAKER_TRAINING" to "off",
            "BREAKER_SYNC_API_TRAINING_DATA" to "never",
            "BREAKER_SYNC_API_TRAINING_URL" to stub.url.removeSuffix("internal/v1/account-erase"),
        )
        assertEquals(DeleteOutcome.TrainingOff, delete(accountDeleter(env, rig.accounts, rig.tokens, KEY)))
        assertEquals(1, stub.requests.size)
        val nobody = env + ("BREAKER_SYNC_API_TRAINING_URL" to closedPortUrl().removeSuffix("internal/v1/account-erase"))
        // No speech queue address here, so the delete ends at that part: training did not stop it.
        assertEquals(DeleteOutcome.SpeechQueueUnavailable, delete(accountDeleter(nobody, rig.accounts, rig.tokens, KEY)))
    }
}
