package dev.breaker.server.training.http

import dev.breaker.server.training.FakeTokens
import dev.breaker.server.training.Fixtures
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The upload route writes exactly the shared example of a receipt. The phone deletes its copy of a recording only on
 * this body, and its tests read the same file, so a change of the route's words is red here before a phone meets it.
 */
class TrainingReceiptExampleTest {
    private val pair = Fixtures.store()

    @After
    fun close() = pair.second.close()

    /** The example file, found by walking up from the module folder to the repository root. */
    private fun example(): String {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("training: no folder with settings.gradle.kts at or above the test folder")
        return File(root, "shared/modules/api-contracts/examples/training_sample_receipt.json").readText(Charsets.UTF_8).removeSuffix("\n")
    }

    @Test
    fun a_stored_sample_answers_the_shared_example_and_a_repeat_answers_it_again() = testApplication {
        application { TrainingApi(pair.first, FakeTokens.standard(), null) { }.install(this) }
        val wav = Fixtures.wav(32_000)
        assertEquals("training: the clip is not the size the example names", 64_044, wav.size)
        for (round in listOf("the first upload", "a repeat")) {
            val answer = client.put("/v1/training/samples/wake/sample-0001") {
                header("Authorization", "Bearer ${FakeTokens.ALICE}")
                setBody(wav)
            }
            assertEquals("training: $round did not answer as stored", HttpStatusCode.OK, answer.status)
            assertEquals("training: $round does not write the shared receipt example the phone reads", example(), answer.bodyAsText())
        }
    }
}
