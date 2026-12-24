package dev.breaker.server.training.http

import dev.breaker.server.training.FakeTokens
import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.buildTrainingApi
import dev.breaker.server.training.config.TrainingConfig
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.trainer.NoTrainer
import dev.breaker.server.training.worker.TrainingWorker
import dev.breaker.server.training.worker.eraseEverything
import dev.breaker.shared.api.TrainingKind
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY = "kkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkk"
private const val PATH = "/internal/v1/account-erase"
private const val ERASED = """{"status":"erased"}"""
private const val UNAUTHORIZED = """{"error":"unauthorized"}"""
private const val BAD = """{"error":"bad_request"}"""
private const val TOO_LARGE = """{"error":"payload_too_large"}"""
private const val UNAVAILABLE = """{"error":"unavailable"}"""

/** `POST /internal/v1/account-erase`: every answer with its whole body, and what it leaves in each table. */
class AccountEraseRouteTest {
    private val pair = Fixtures.store()
    private val store: TrainingStore = pair.first
    private val work: File = Files.createTempDirectory("erase-route").toFile()
    private val worker = TrainingWorker(store, NoTrainer, work)
    private val alice = FakeTokens.ALICE_ID
    private val bob = FakeTokens.BOB_ID

    @After
    fun close() {
        pair.second.close()
        work.deleteRecursively()
    }

    private val eraser = AccountEraser(KEY) { id, gone -> eraseEverything(store, worker, id, gone) }

    private fun app(with: AccountEraser = eraser, block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { TrainingApi(store, FakeTokens.standard(), null, with) { }.install(this) }
        block()
    }

    private suspend fun ApplicationTestBuilder.erase(body: String, key: String? = KEY): HttpResponse = client.post(PATH) {
        key?.let { header("X-Service-Key", it) }
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.expect(status: HttpStatusCode, body: String, answer: HttpResponse, what: String = "") {
        assertEquals(what, status, answer.status)
        assertEquals(what, body, answer.bodyAsText())
    }

    private fun body(id: Long, gone: Boolean) = """{"account_id":$id,"gone":$gone}"""

    /** For each account one sample, one done job with its model and then one queued job. */
    private fun fill(vararg accounts: Long): Unit = runBlocking {
        for (account in accounts) {
            store.putSample(account, TrainingKind.WAKE, "w1", Fixtures.wav(10))
            store.startJob(account)
            store.finishDone(store.claimNext()!!, ByteArray(8) { 1 }, "ab".repeat(32), 1)
        }
        for (account in accounts) store.startJob(account)
    }

    private fun rows(table: String, account: Long): Int = runBlocking {
        pair.second.transaction { c ->
            c.prepareStatement("SELECT COUNT(1) FROM $table WHERE account_id = ?").use { s ->
                s.setLong(1, account)
                s.executeQuery().use { r -> r.next(); r.getInt(1) }
            }
        }
    }

    private fun generation(account: Long): Long? = runBlocking {
        pair.second.transaction { c ->
            c.prepareStatement("SELECT generation FROM accounts WHERE account_id = ?").use { s ->
                s.setLong(1, account)
                s.executeQuery().use { r -> if (r.next()) r.getLong(1) else null }
            }
        }
    }

    private fun held(account: Long) = listOf("samples", "models", "jobs").map { rows(it, account) }

    @Test
    fun a_missing_or_wrong_key_is_401_before_the_body_is_read_and_nothing_is_erased() {
        fill(alice)
        app {
            for (key in listOf(null, "", "wrong", KEY + "k", KEY.dropLast(1))) {
                expect(HttpStatusCode.Unauthorized, UNAUTHORIZED, erase(body(alice, true), key), "key $key")
            }
            expect(HttpStatusCode.Unauthorized, UNAUTHORIZED, erase("x".repeat(10_000), null), "a big body without a key")
        }
        assertEquals(listOf(1, 1, 2), held(alice))
    }

    @Test
    fun with_no_configured_key_every_call_is_401_and_nothing_is_erased() {
        fill(alice)
        for (configured in listOf("", "   ")) {
            var calls = 0
            app(AccountEraser(configured) { id, gone -> calls++; eraseEverything(store, worker, id, gone) }) {
                for (key in listOf(null, "", "   ", "some-key")) {
                    val what = "configured '$configured', header $key"
                    expect(HttpStatusCode.Unauthorized, UNAUTHORIZED, erase(body(alice, true), key), what)
                }
            }
            assertEquals(0, calls)
        }
        testApplication {
            application { TrainingApi(store, FakeTokens.standard()).install(this) }
            for (key in listOf(null, "", "some-key")) {
                expect(HttpStatusCode.Unauthorized, UNAUTHORIZED, erase(body(alice, true), key), "no eraser, header $key")
            }
        }
        assertEquals(listOf(1, 1, 2), held(alice))
    }

    @Test
    fun a_body_over_the_cap_is_413_and_one_at_the_cap_is_read() = app {
        val good = body(alice, false)
        expect(HttpStatusCode.OK, ERASED, erase(good + " ".repeat(4096 - good.length)))
        expect(HttpStatusCode.PayloadTooLarge, TOO_LARGE, erase(good + " ".repeat(4097 - good.length)))
    }

    @Test
    fun anything_but_exactly_the_two_members_is_400_and_erases_nothing() {
        fill(alice)
        app {
            val bad = listOf(
                "", "{}", "[]", "null",
                """{"account_id":$alice}""",
                """{"gone":true}""",
                """{"account_id":$alice,"gone":true,"extra":1}""",
                """{"account_id":$alice,"account_id":$alice}""",
                """{"account_id":0,"gone":true}""",
                """{"account_id":-1,"gone":true}""",
                """{"account_id":"$alice","gone":true}""",
                """{"account_id":$alice.5,"gone":true}""",
                """{"account_id":9999999999999999999,"gone":true}""",
                """{"account_id":$alice,"gone":"true"}""",
                """{"account_id":$alice,"gone":1}""",
                """{"account_id":$alice,"gone":true} x""",
            )
            for (text in bad) expect(HttpStatusCode.BadRequest, BAD, erase(text), "body $text")
        }
        assertEquals(listOf(1, 1, 2), held(alice))
    }

    @Test
    fun samples_model_and_jobs_of_one_account_go_and_the_other_account_keeps_all() {
        fill(alice, bob)
        app {
            expect(HttpStatusCode.OK, ERASED, erase("""{ "gone": false, "account_id": $alice }"""))
            assertEquals(listOf(0, 0, 0), held(alice))
            assertEquals(listOf(1, 1, 2), held(bob))
            assertEquals("the accounts row stays and its generation moves on", 1L, generation(alice))
            assertEquals(0L, generation(bob))
            expect(HttpStatusCode.OK, ERASED, erase(body(alice, false)), "a second call")
            assertEquals(2L, generation(alice))
            expect(HttpStatusCode.OK, ERASED, erase(body(404, false)), "an account never seen")
            assertNull("an id never seen gets no row", generation(404))
        }
    }

    @Test
    fun after_gone_true_a_sample_and_a_job_start_are_401_and_nothing_is_stored() = app {
        expect(HttpStatusCode.OK, ERASED, erase(body(alice, true)))
        expect(HttpStatusCode.OK, ERASED, erase(body(alice, false)), "a later gone=false takes nothing out of the set")
        val upload = client.put("/v1/training/samples/wake/late") {
            header("Authorization", "Bearer ${FakeTokens.ALICE}")
            setBody(Fixtures.wav(10))
        }
        expect(HttpStatusCode.Unauthorized, Errors.UNAUTHORIZED, upload)
        val start = client.post("/v1/training/jobs") { header("Authorization", "Bearer ${FakeTokens.ALICE}") }
        expect(HttpStatusCode.Unauthorized, Errors.UNAUTHORIZED, start)
        assertEquals(listOf(0, 0, 0), held(alice))
        val other = client.post("/v1/training/jobs") { header("Authorization", "Bearer ${FakeTokens.BOB}") }
        assertEquals(HttpStatusCode.Accepted, other.status)
    }

    @Test
    fun after_gone_true_a_delete_of_the_samples_is_401_and_makes_no_row() {
        fill(alice)
        app {
            expect(HttpStatusCode.OK, ERASED, erase(body(alice, true)))
            assertNull("the row goes with the account", generation(alice))
            val delete = client.delete("/v1/training/samples") { header("Authorization", "Bearer ${FakeTokens.ALICE}") }
            expect(HttpStatusCode.Unauthorized, Errors.UNAUTHORIZED, delete)
            assertNull(generation(alice))
        }
    }

    @Test
    fun a_second_erase_with_gone_true_is_200_and_makes_no_row() {
        fill(alice)
        app {
            expect(HttpStatusCode.OK, ERASED, erase(body(alice, true)))
            expect(HttpStatusCode.OK, ERASED, erase(body(alice, true)), "a second call")
            expect(HttpStatusCode.OK, ERASED, erase(body(alice, false)), "then one with gone=false")
        }
        assertNull(generation(alice))
    }

    @Test
    fun after_gone_false_a_sample_and_a_job_start_are_taken_again() = app {
        expect(HttpStatusCode.OK, ERASED, erase(body(alice, false)))
        val upload = client.put("/v1/training/samples/wake/again") {
            header("Authorization", "Bearer ${FakeTokens.ALICE}")
            setBody(Fixtures.wav(10))
        }
        assertEquals(HttpStatusCode.OK, upload.status)
        val start = client.post("/v1/training/jobs") { header("Authorization", "Bearer ${FakeTokens.ALICE}") }
        assertEquals(HttpStatusCode.Accepted, start.status)
    }

    @Test
    fun an_erase_that_is_not_complete_or_fails_is_the_fixed_503() {
        app(AccountEraser(KEY) { _, _ -> false }) {
            expect(HttpStatusCode.ServiceUnavailable, UNAVAILABLE, erase(body(alice, true)), "not all gone yet")
        }
        pair.second.close()
        app { expect(HttpStatusCode.ServiceUnavailable, UNAVAILABLE, erase(body(alice, true)), "the store fails") }
    }

    @Test
    fun the_api_the_service_builds_answers_the_erase_with_its_service_key() {
        fill(alice)
        val config = TrainingConfig("127.0.0.1", 1, ":memory:", work.path, "http://127.0.0.1:1/", KEY, null, null, 60, false)
        testApplication {
            application { buildTrainingApi(store, worker, config).install(this) }
            expect(HttpStatusCode.Unauthorized, UNAUTHORIZED, erase(body(alice, true), "wrong"))
            expect(HttpStatusCode.OK, ERASED, erase(body(alice, true)))
        }
        assertEquals(listOf(0, 0, 0), held(alice))
    }
}
