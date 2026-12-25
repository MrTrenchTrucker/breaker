package dev.breaker.server.syncapi.models

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.Headers
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before

internal const val MANIFEST_PATH = "/v1/models/manifest.json"
internal const val FILES_PATH = "/v1/models/files/"

/** The two model routes on their own, over a models folder on disk and a real counter store. */
internal abstract class ModelRouteTestBase : TempDatabaseTest() {

    protected class Reply(val status: HttpStatusCode, val headers: Headers, val bytes: ByteArray) {
        val text: String get() = bytes.toString(Charsets.UTF_8)
    }

    protected lateinit var temp: TempDatabase
    protected lateinit var accounts: AccountStore
    protected lateinit var outside: Path
    protected lateinit var models: Path

    protected val sha = "0123456789abcdef".repeat(4)
    protected val otherSha = "fedcba9876543210".repeat(4)

    // Longer than three chunks and not a whole number of them. No two chunks are alike.
    protected val archiveBytes = ByteArray(200_001) { index -> (index * 31 + index / 251).toByte() }

    @Before
    fun makeModelsFolder() {
        temp = openTemp()
        accounts = AccountFixtures.newStore(temp)
        outside = Files.createTempDirectory("model-route-test")
        models = Files.createDirectory(outside.resolve("models"))
    }

    @After
    fun removeModelsFolder() {
        outside.toFile().deleteRecursively()
    }

    protected fun writeManifest(bytes: ByteArray) {
        Files.write(models.resolve("manifest.json"), bytes)
    }

    protected fun writeArchive(name: String = sha, bytes: ByteArray = archiveBytes): Path {
        val archives = Files.createDirectories(models.resolve("archives"))
        return Files.write(archives.resolve("$name.tar.bz2"), bytes)
    }

    /** The source address is played by the test header X-Test-Peer. */
    protected fun countersOn(database: TempDatabase): RateLimitCounterStore =
        RateLimitCounterStore(
            database.db,
            AccountFixtures.fixedClock,
            peerOf = { call -> call.request.headers["X-Test-Peer"].orEmpty() },
        )

    protected fun withModels(
        counters: RateLimitCounterStore = countersOn(temp),
        lengthOf: (Path) -> Long? = ::regularFileLength,
        opener: (Path) -> SeekableByteChannel = ::openForReading,
        block: suspend ApplicationTestBuilder.() -> Unit,
    ) {
        runBlocking {
            testApplication {
                application {
                    routing { modelFilesRoute(models.toString(), counters, accounts.settings, lengthOf, opener) }
                }
                block()
            }
        }
    }

    protected suspend fun ApplicationTestBuilder.ask(
        path: String,
        peer: String = "a",
        headers: List<Pair<String, String>> = emptyList(),
    ): Reply {
        val response = client.get(path) {
            header("X-Test-Peer", peer)
            for ((name, value) in headers) header(name, value)
        }
        return Reply(response.status, response.headers, response.body<ByteArray>())
    }

    protected fun assertJson(claim: String, status: HttpStatusCode, body: String, reply: Reply) {
        assertEquals("sync-api: $claim status", status, reply.status)
        assertEquals("sync-api: $claim body", body, reply.text)
        assertEquals("sync-api: $claim content type", "application/json", reply.headers["Content-Type"])
    }

    protected fun assertNotFound(claim: String, reply: Reply) =
        assertJson(claim, HttpStatusCode.NotFound, """{"error":"not_found"}""", reply)

    protected fun assertWholeArchive(claim: String, reply: Reply, bytes: ByteArray = archiveBytes) {
        assertEquals("sync-api: $claim status", HttpStatusCode.OK, reply.status)
        assertArrayEquals("sync-api: $claim bytes", bytes, reply.bytes)
        assertEquals("sync-api: $claim has no Content-Range", null, reply.headers["Content-Range"])
    }
}
