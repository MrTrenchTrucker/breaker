package dev.breaker.dictation.wiring

import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reader of the two small JSON replies of the training operations. It accepts one flat object of short plain
 * values, reads the string fields and nothing else, and answers null for anything that is not that. Not tried against
 * a live server.
 */
class TrainingReplyJsonTest {

    private fun bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    @Test
    fun `a flat object gives its string fields and leaves out numbers, booleans and null`() {
        val fields = TrainingReplyJson.fields(bytes(" { \"a\" : \"x-1\" , \"n\": 12, \"t\": true, \"f\":false, \"z\": null, \"b\":\"\" } "))
        assertEquals("app: the string fields were not read as they are", mapOf("a" to "x-1", "b" to ""), fields)
    }

    @Test
    fun `an empty object is an empty reply`() {
        assertEquals("app: an empty object was not empty", emptyMap<String, String>(), TrainingReplyJson.fields(bytes("{}")))
    }

    @Test
    fun `text that is not one flat object of plain values is no reply`() {
        val bad = listOf(
            "",
            "[]",
            "{\"a\":{\"b\":\"c\"}}",
            "{\"a\":[\"c\"]}",
            "{\"a\":\"x\\ny\"}",
            "{\"a\":\"" + "x".repeat(65) + "\"}",
            "{\"a\":\"x\",\"a\":\"y\"}",
            "{\"a\":\"x\"} trailing",
            "{\"a\":\"x\",}",
            "{\"a\":1.5}",
            "{a:\"x\"}",
            "{\"a\":\"two words\"}",
        )
        for (text in bad) {
            assertNull("app: '$text' was read as a reply", TrainingReplyJson.fields(bytes(text)))
        }
    }

    @Test
    fun `a body over 4096 bytes is no reply and one of exactly 4096 is read`() {
        val fill = " ".repeat(4096 - "{\"a\":\"x\"}".length)
        assertNull("app: a body of 4097 bytes was read", TrainingReplyJson.fields(bytes("{\"a\":\"x\"}$fill ")))
        assertEquals("app: a body of 4096 bytes was not read", mapOf("a" to "x"), TrainingReplyJson.fields(bytes("{\"a\":\"x\"}$fill")))
    }

    @Test
    fun `an id is 1 to 64 letters, digits, underscore and hyphen`() {
        for (good in listOf("job-1", "A_b-9", "x".repeat(64), "7")) {
            assertTrue("app: '$good' was refused as an id", TrainingReplyJson.isId(good))
        }
        for (bad in listOf("", "x".repeat(65), "a b", "a/b", "a.b", "\u00e9", "a\n")) {
            assertFalse("app: '$bad' was accepted as an id", TrainingReplyJson.isId(bad))
        }
    }

    @Test
    fun `a job needs an id that fits and a known state`() {
        assertEquals("app: a started job was not read", JobId("job-1"), TrainingReplyJson.job(bytes("{\"job_id\":\"job-1\",\"state\":\"queued\"}")))
        assertNull("app: a job without a state was read", TrainingReplyJson.job(bytes("{\"job_id\":\"job-1\"}")))
        assertNull("app: a job with an unknown state was read", TrainingReplyJson.job(bytes("{\"job_id\":\"job-1\",\"state\":\"x\"}")))
        assertNull("app: a job with a slash in its id was read", TrainingReplyJson.job(bytes("{\"job_id\":\"a/b\",\"state\":\"done\"}")))
    }

    @Test
    fun `a field the phone does not use is ignored`() {
        val body = bytes("{\"job_id\":\"job-1\",\"state\":\"running\",\"position\":3,\"note\":\"later\"}")
        assertEquals("app: an extra field broke the status", JobStatus.Running, TrainingReplyJson.status(body, "job-1"))
    }

    @Test
    fun `the status of another job is no status`() {
        assertNull("app: the status of another job was read", TrainingReplyJson.status(bytes("{\"job_id\":\"job-2\",\"state\":\"done\"}"), "job-1"))
    }
}
