package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.AccountGoneException
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.server.request.receiveMultipart
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SERVICE_KEY = "service-key-of-the-test"
private const val PATH = "/internal/v1/account-erase"
private const val ERASED = "{\"status\":\"erased\"}"
private const val UNAUTHORIZED = "{\"error\":\"unauthorized\"}"
private const val BAD_REQUEST = "{\"error\":\"bad_request\"}"
private const val UNAVAILABLE = "{\"error\":\"unavailable\"}"

internal class AccountEraseRouteTest : TempDatabaseTest() {

    private fun store(temp: TempDatabase): JobStore = JobFixtures.store(temp, MutableClock(JobFixtures.START))

    private fun withRoute(store: JobStore, key: String = SERVICE_KEY, block: suspend (HttpClient) -> Unit) {
        testApplication {
            application {
                TranscriptionApi(store, {}, tokenCheck = FakeTokenCheck(), accountEraseKey = key).install(this)
            }
            block(client)
        }
    }

    private suspend fun erase(client: HttpClient, body: String, key: String? = SERVICE_KEY): Pair<Int, String> {
        val response = client.post(PATH) {
            if (key != null) header("X-Service-Key", key)
            setBody(body)
        }
        return response.status.value to response.bodyAsText()
    }

    private suspend fun jobs(temp: TempDatabase): Long =
        temp.db.transaction { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM jobs").single() }

    private fun order(account: Long, gone: Boolean): String = "{\"account_id\":$account,\"gone\":$gone}"

    @Test
    fun `the call erases the account and can be repeated, also for an account never seen`() {
        val temp = openTemp()
        val store = store(temp)
        withRoute(store) { client ->
            store.enqueue(OWNER_ACCOUNT_ID, JobFixtures.audio(1))
            store.enqueue(2L, JobFixtures.audio(2))
            assertEquals(200 to ERASED, erase(client, order(OWNER_ACCOUNT_ID, false)))
            assertEquals("the job of the account is gone, the other stays", 1L, jobs(temp))
            assertEquals(200 to ERASED, erase(client, order(OWNER_ACCOUNT_ID, false)))
            assertEquals(200 to ERASED, erase(client, order(999L, true)))
            assertEquals(200 to ERASED, erase(client, " {\n \"gone\" : false , \"account_id\" : 2 }\n"))
            assertEquals("members in the other order are taken", 0L, jobs(temp))
        }
    }

    @Test
    fun `a missing or wrong key is 401 before the body is looked at and nothing is erased`() {
        val temp = openTemp()
        val store = store(temp)
        withRoute(store) { client ->
            store.enqueue(1L, JobFixtures.audio(1))
            val wrong = listOf(null, "", "wrong", SERVICE_KEY + "x", SERVICE_KEY.dropLast(1), SERVICE_KEY.uppercase())
            for (key in wrong) {
                assertEquals("key $key", 401 to UNAUTHORIZED, erase(client, order(1L, false), key))
                assertEquals("a long body, key $key", 401 to UNAUTHORIZED, erase(client, "x".repeat(5000), key))
            }
            assertEquals("nothing is erased", 1L, jobs(temp))
        }
    }

    @Test
    fun `a body over 4096 bytes is 413 and one of exactly 4096 is taken`() {
        val temp = openTemp()
        withRoute(store(temp)) { client ->
            val body = order(1L, false)
            assertEquals(200 to ERASED, erase(client, body + " ".repeat(4096 - body.length)))
            assertEquals(
                413 to "{\"error\":\"payload_too_large\"}",
                erase(client, body + " ".repeat(4097 - body.length)),
            )
        }
    }

    @Test
    fun `anything but the two members with their types and an id above 0 is 400 and nothing is erased`() {
        val temp = openTemp()
        val store = store(temp)
        val bad = listOf(
            "",
            "{}",
            "[1,true]",
            "{\"account_id\":1}",
            "{\"gone\":true}",
            "{\"account_id\":1,\"gone\":true,\"x\":1}",
            "{\"account_id\":1,\"account_id\":1}",
            "{\"gone\":true,\"gone\":true}",
            "{\"account_id\":0,\"gone\":true}",
            "{\"account_id\":-1,\"gone\":true}",
            "{\"account_id\":\"1\",\"gone\":true}",
            "{\"account_id\":1.5,\"gone\":true}",
            "{\"account_id\":1e3,\"gone\":true}",
            "{\"account_id\":99999999999999999999,\"gone\":true}",
            "{\"account_id\":9999999999999999999,\"gone\":true}",
            "{\"account_id\":1,\"gone\":\"true\"}",
            "{\"account_id\":1,\"gone\":1}",
            "{\"account_id\":1,\"gone\":null}",
            "{\"account_id\":1,\"gone\":true}x",
        )
        withRoute(store) { client ->
            store.enqueue(1L, JobFixtures.audio(1))
            for (body in bad) {
                assertEquals("body $body", 400 to BAD_REQUEST, erase(client, body))
            }
            assertEquals("nothing is erased", 1L, jobs(temp))
        }
    }

    @Test
    fun `a store that fails is 503`() {
        val temp = openTemp()
        val store = store(temp)
        withRoute(store) { client ->
            temp.db.close()
            assertEquals(503 to UNAVAILABLE, erase(client, order(1L, false)))
        }
    }

    @Test
    fun `a busy log is still 200 inside 2 s, the connection waits as before and the next call is 200`() {
        val temp = openTemp()
        val store = store(temp)
        withRoute(store) { client ->
            store.enqueue(1L, JobFixtures.MARKER_AUDIO)
            val reader = dev.breaker.server.whisper.db.HeldSnapshot.open(temp.file)
            val started = System.nanoTime()
            val first = try {
                erase(client, order(1L, false))
            } finally {
                dev.breaker.server.whisper.db.HeldSnapshot.release(reader)
            }
            val millis = (System.nanoTime() - started) / 1_000_000
            assertEquals(200 to ERASED, first)
            assertTrue("the answer took $millis ms", millis < 2_000)
            val wait = temp.db.transaction { TestDatabases.longs(it, "PRAGMA busy_timeout").single() }
            assertEquals("the wait of the connection afterwards", 5_000L, wait)
            assertEquals(200 to ERASED, erase(client, order(1L, false)))
        }
    }

    @Test
    fun `a final erase with a busy log is 503, and the same call is 200 once the reader is gone`() {
        val temp = openTemp()
        val store = store(temp)
        withRoute(store) { client ->
            store.enqueue(1L, JobFixtures.MARKER_AUDIO)
            val reader = dev.breaker.server.whisper.db.HeldSnapshot.open(temp.file)
            val first = try {
                erase(client, order(1L, true))
            } finally {
                dev.breaker.server.whisper.db.HeldSnapshot.release(reader)
            }
            assertEquals(503 to UNAVAILABLE, first)
            assertEquals("the rows are gone already", 0L, jobs(temp))
            TestDatabases.expectFailure<AccountGoneException>("an upload of the gone account") {
                store.enqueue(1L, JobFixtures.audio(1))
            }
            val before = TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE)
            assertTrue("the bytes are still in a file", before.isNotEmpty())

            assertEquals(200 to ERASED, erase(client, order(1L, true)))
            assertEquals("bytes left", emptyList<String>(), TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE))
        }
    }

    @Test
    fun `with a blank service key every call is 401 and nothing is erased`() {
        val temp = openTemp()
        val store = store(temp)
        for (configured in listOf("", "   ")) {
            withRoute(store, key = configured) { client ->
                store.enqueue(1L, JobFixtures.audio(1))
                for (presented in listOf(null, "", "   ", SERVICE_KEY)) {
                    val answer = erase(client, order(1L, false), presented)
                    assertEquals("configured '$configured', header '$presented'", 401 to UNAUTHORIZED, answer)
                }
            }
        }
        assertEquals("nothing is erased", 2L, runBlocking { jobs(temp) })
    }

    @Test
    fun `an api built without a service key answers 401`() {
        val temp = openTemp()
        val store = store(temp)
        testApplication {
            application { TranscriptionApi(store, {}, tokenCheck = FakeTokenCheck()).install(this) }
            assertEquals(401 to UNAUTHORIZED, erase(client, order(1L, false), null))
            assertEquals(401 to UNAUTHORIZED, erase(client, order(1L, false), ""))
        }
    }

    private suspend fun upload(client: HttpClient): Pair<Int, String> {
        val response = client.post("/v1/audio/transcriptions") {
            header("Authorization", "Bearer token")
            setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
        }
        return response.status.value to response.bodyAsText()
    }

    @Test
    fun `an upload of a gone account is refused with the 401 of a dead token and stores nothing`() {
        val temp = openTemp()
        withRoute(store(temp)) { client ->
            erase(client, order(OWNER_ACCOUNT_ID, false))
            assertEquals("an account that may stay is taken", 202, upload(client).first)
            erase(client, order(OWNER_ACCOUNT_ID, true))
            assertEquals(401 to UNAUTHORIZED, upload(client))
            assertEquals("nothing is stored", 0L, jobs(temp))
        }
    }

    @Test
    fun `an upload whose body arrives while the account is deleted stores nothing`() {
        val temp = openTemp()
        val store = store(temp)
        testApplication {
            application {
                TranscriptionApi(
                    store,
                    {},
                    readMultipart = {
                        // The token check is passed already.
                        store.eraseAccount(OWNER_ACCOUNT_ID, true)
                        receiveMultipart(formFieldLimit = MAX_AUDIO_BYTES + 1)
                    },
                    tokenCheck = FakeTokenCheck(),
                ).install(this)
            }
            assertEquals(401 to UNAUTHORIZED, upload(client))
            assertEquals("nothing is stored", 0L, jobs(temp))
        }
    }
}
