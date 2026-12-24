package dev.breaker.server.syncapi.status

import com.sun.net.httpserver.HttpServer
import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.admin.ForwarderState
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.syncApiModule
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

private const val SYNC_AND_WHISPER = """{"name":"sync-api","up":true},{"name":"whisper-server","up":true}"""

/** The speech-service entry of `GET /v1/status`: its words, when it is listed, and when it is asked again. */
internal class StatusSpeechEntryTest : TempDatabaseTest() {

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

    private fun statusWith(whisperUp: Boolean, speech: suspend (String) -> ForwarderState): String {
        val whisper = StatusProbe("http://whisper.test/health", { whisperUp }, AccountFixtures.fixedClock)
        val forwarder = ForwarderStatus(
            "http://whisper.test/health/forwarder",
            { url -> asked.incrementAndGet(); speech(url) },
            AccountFixtures.fixedClock,
        )
        var body: String? = null
        testApplication {
            application { routing { statusRoute(tokens, whisper, forwarder) } }
            val response = client.get("/v1/status") { header("Authorization", auth) }
            assertEquals("sync-api: status", HttpStatusCode.OK, response.status)
            body = response.bodyAsText()
        }
        return checkNotNull(body)
    }

    @Test
    fun `a speech service that answers is up and has no reason`() {
        assertEquals(
            """{"services":[$SYNC_AND_WHISPER,{"name":"speech-service","up":true}]}""",
            statusWith(whisperUp = true) { ForwarderState.REACHABLE },
        )
    }

    @Test
    fun `every other state is down with its own word`() {
        val words = mapOf(
            ForwarderState.NOT_REACHABLE to "not_reachable",
            ForwarderState.KEY_REFUSED to "key_refused",
            ForwarderState.SWITCHED_OFF to "switched_off",
            ForwarderState.SETTING_UNKNOWN to "setting_unknown",
        )
        assertEquals("sync-api: every state but reachable", ForwarderState.entries.toSet() - ForwarderState.REACHABLE, words.keys)
        for ((state, word) in words) {
            assertEquals(
                """{"services":[$SYNC_AND_WHISPER,{"name":"speech-service","up":false,"reason":"$word"}]}""",
                statusWith(whisperUp = true) { state },
            )
        }
    }

    // The body is compared whole, so neither the address nor the text of the failure is in it.
    @Test
    fun `a failing check is not reachable and says nothing more`() {
        assertEquals(
            """{"services":[$SYNC_AND_WHISPER,{"name":"speech-service","up":false,"reason":"not_reachable"}]}""",
            statusWith(whisperUp = true) { url -> throw IllegalStateException("no answer from $url") },
        )
    }

    @Test
    fun `while whisper-server is down the speech service is neither listed nor asked`() {
        assertEquals(
            """{"services":[{"name":"sync-api","up":true},{"name":"whisper-server","up":false}]}""",
            statusWith(whisperUp = false) { ForwarderState.REACHABLE },
        )
        assertEquals("sync-api: questions", 0, asked.get())
    }

    // Through syncApiModule: the check URL comes from the health URL, and a saved or removed setting drops the kept answer.
    @Test(timeout = 30_000)
    fun `the module lists the speech service and a PUT or DELETE makes it ask again`() {
        val word = AtomicReference("reachable")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health") { exchange ->
            val text = if (exchange.requestURI.path == "/health/forwarder") """{"forwarder":"${word.get()}"}""" else """{"status":"ok"}"""
            val bytes = text.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            runBlocking<Unit> {
                testApplication {
                    application {
                        syncApiModule(
                            AccountFixtures.newStore(temp),
                            tokens,
                            SyncRouteTestSupport.newStore(temp),
                            HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                            whisperHealthUrl = "http://127.0.0.1:${server.address.port}/health",
                        )
                    }
                    suspend fun status(): String = client.get("/v1/status") { header("Authorization", auth) }.bodyAsText()
                    val up = """{"services":[$SYNC_AND_WHISPER,{"name":"speech-service","up":true}]}"""
                    val off = """{"services":[$SYNC_AND_WHISPER,{"name":"speech-service","up":false,"reason":"switched_off"}]}"""

                    assertEquals("sync-api: up", up, status())
                    word.set("switched_off")
                    assertEquals("sync-api: the kept answer", up, status())
                    val put = client.put("/v1/admin/transcription-service") {
                        header("Authorization", auth)
                        contentType(ContentType.Application.Json)
                        setBody("""{"name":"svc","base_url":"http://a.example:8000","enabled":false}""")
                    }
                    assertEquals("sync-api: PUT", HttpStatusCode.OK, put.status)
                    assertEquals("sync-api: asked again after the PUT", off, status())
                    word.set("reachable")
                    assertEquals("sync-api: the kept answer again", off, status())
                    val delete = client.delete("/v1/admin/transcription-service") { header("Authorization", auth) }
                    assertEquals("sync-api: DELETE", HttpStatusCode.OK, delete.status)
                    assertEquals("sync-api: asked again after the DELETE", up, status())
                }
            }
        } finally {
            server.stop(0)
        }
    }
}
