package dev.breaker.server.syncapi.models

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The two limits of the model routes: per address, for all addresses together, and what lifts them. */
internal class ModelRoutesLimitTest : ModelRouteTestBase() {

    private val refusal = """{"error":"rate_limited","message":"Too many requests."}"""

    private fun assertLimited(claim: String, wait: String, reply: Reply) {
        assertJson(claim, HttpStatusCode.TooManyRequests, refusal, reply)
        assertEquals("sync-api: $claim Retry-After", wait, reply.headers["Retry-After"])
    }

    /** A window that began [ageMillis] ago with [count] requests of [address] in it. */
    private fun seed(route: String, address: String, count: Int, ageMillis: Long = 0) {
        inTransaction(temp) { connection ->
            connection.prepareStatement(
                "INSERT INTO rate_limit_counters (route, address, count, window_start_ms) VALUES (?, ?, ?, ?)",
            ).use { statement ->
                statement.setString(1, route)
                statement.setString(2, address)
                statement.setInt(3, count)
                statement.setLong(4, AccountFixtures.FIXED_MILLIS - ageMillis)
                statement.executeUpdate()
            }
        }
    }

    /** Every counter row, as "route address count". */
    private fun counted(): List<String> =
        inTransaction(temp) { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT route, address, count FROM rate_limit_counters ORDER BY route, address").use { rows ->
                    val lines = ArrayList<String>()
                    while (rows.next()) lines.add(rows.getString(1) + " " + rows.getString(2) + " " + rows.getLong(3))
                    lines
                }
            }
        }

    @Test
    fun `the 31st manifest read of one address is refused and another address is not`() {
        writeManifest("{}".toByteArray())
        withModels {
            repeat(30) { assertEquals("sync-api: read $it", HttpStatusCode.OK, ask(MANIFEST_PATH).status) }
            assertLimited("read 31", "60", ask(MANIFEST_PATH))
            assertEquals("sync-api: another address", HttpStatusCode.OK, ask(MANIFEST_PATH, "b").status)
        }
        assertEquals(
            "sync-api: the refused read is not counted",
            listOf("models-manifest * 31", "models-manifest a 30", "models-manifest b 1"),
            counted(),
        )
    }

    // The manifest is not there: every read is a 404, and it counts like any other.
    @Test
    fun `reads that find nothing count too and the limit is asked first`() {
        withModels {
            repeat(30) { assertNotFound("read $it", ask(MANIFEST_PATH)) }
            assertLimited("read 31", "60", ask(MANIFEST_PATH))
            repeat(6) { assertNotFound("file $it", ask(FILES_PATH + "not-a-name")) }
            assertLimited("file 7", "60", ask(FILES_PATH + "not-a-name"))
        }
    }

    @Test
    fun `the 7th archive request of one address is refused and another address is not`() {
        writeArchive()
        withModels {
            repeat(6) { assertWholeArchive("request $it", ask(FILES_PATH + sha)) }
            assertLimited("request 7", "60", ask(FILES_PATH + sha))
            assertWholeArchive("another address", ask(FILES_PATH + sha, "b"))
        }
        assertEquals(
            "sync-api: the refused request is not counted, and the manifest has a count of its own",
            listOf("models-file * 7", "models-file a 6", "models-file b 1"),
            counted(),
        )
    }

    @Test
    fun `all addresses together may read the manifest 600 times and ask for 60 archives in one window`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        seed("models-manifest", RateLimitCounterStore.GLOBAL_ADDRESS, 599)
        seed("models-file", RateLimitCounterStore.GLOBAL_ADDRESS, 59)
        withModels {
            assertEquals("sync-api: read 600", HttpStatusCode.OK, ask(MANIFEST_PATH, "c").status)
            assertLimited("read 601", "60", ask(MANIFEST_PATH, "d"))
            assertWholeArchive("archive 60", ask(FILES_PATH + sha, "c"))
            assertLimited("archive 61", "60", ask(FILES_PATH + sha, "d"))
        }
    }

    @Test
    fun `the wait is the rest of the window and a new window starts at zero`() {
        writeArchive()
        seed("models-file", "a", 6, ageMillis = 59_500)
        seed("models-file", "b", 6, ageMillis = 60_000)
        withModels {
            assertLimited("half a second left", "1", ask(FILES_PATH + sha, "a"))
            assertWholeArchive("the window is over", ask(FILES_PATH + sha, "b"))
        }
    }

    @Test
    fun `with the admin switch off there is no limit and nothing is counted`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        runBlocking { accounts.settings.setRateLimitsEnabled(false) }
        withModels {
            repeat(31) { assertEquals("sync-api: read $it", HttpStatusCode.OK, ask(MANIFEST_PATH).status) }
            repeat(7) { assertWholeArchive("request $it", ask(FILES_PATH + sha)) }
        }
        assertEquals("sync-api: rows", emptyList<String>(), counted())
    }

    // The counters run on a second database that is closed: only the limit is down, the rest of the server is not.
    @Test
    fun `a limiter that cannot be checked lets the requests go on`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        val down = openTemp()
        val counters = countersOn(down)
        down.closeKeepingFiles()
        withModels(counters) {
            assertEquals("sync-api: manifest", HttpStatusCode.OK, ask(MANIFEST_PATH).status)
            assertWholeArchive("archive", ask(FILES_PATH + sha))
        }
    }
}
