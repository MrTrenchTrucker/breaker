package dev.breaker.server.whisper.worker

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Source pins for the seal step. The sealer must build the box with the shared seal module, never
// open one, and call no logger, print or message accessor. The worker must hand the copy to
// completeWithSealed and keep the plain complete call for a job with no copy. Each rule has a
// broken sample it reports and a clean sample it passes, so a rule that never fires is caught too.
internal class ResultSealerSourceScanTest {

    // Gradle runs tests with the module folder as the working directory.
    private val sealerFile = File("src/main/kotlin/dev/breaker/server/whisper/worker/ResultSealer.kt")
    private val workerFile = File("src/main/kotlin/dev/breaker/server/whisper/worker/QueueWorker.kt")

    // Whitespace is removed before the token checks, so a line break inside a call cannot hide it.
    private fun squeezed(text: String): String = text.filterNot { character -> character.isWhitespace() }

    /** The rule violations in the text of the sealer file; an empty list is a pass. */
    private fun sealerViolations(text: String): List<String> {
        val code = squeezed(text)
        val found = ArrayList<String>()
        if (!code.contains("SealedBox()")) found.add("the sealer must construct SealedBox()")
        if (!code.contains(".seal(")) found.add("the sealer must call .seal(")
        for (token in listOf(".open(", ".message", ".localizedMessage", "Logger", "println(", "logWorkerLine(")) {
            if (code.contains(token)) found.add("forbidden token $token")
        }
        return found
    }

    /** The rule violations in the text of the queue worker file; an empty list is a pass. */
    private fun workerViolations(text: String): List<String> {
        val code = squeezed(text)
        val found = ArrayList<String>()
        if (!code.contains("store.completeWithSealed(jobId,outcome.result,sealed)")) {
            found.add("the copy write through completeWithSealed is missing")
        }
        if (!code.contains("store.complete(jobId,outcome.result)")) {
            found.add("the no-copy write through complete is missing")
        }
        return found
    }

    @Test
    fun `the sealer file builds the box with the seal module, never opens one, and calls no logger, print or message accessor`() {
        assertTrue("whisper-server: the sealer file must exist: ${sealerFile.absolutePath}", sealerFile.isFile)
        assertEquals(
            "whisper-server: the real sealer file must pass the sealer rules",
            emptyList<String>(),
            sealerViolations(sealerFile.readText()),
        )
    }

    @Test
    fun `the sealer rules report each broken sample and pass a clean one`() {
        val clean = "val box = SealedBox().seal(keyBytes, plaintext, cap)\nlog(\"sealed copy refused\")"
        assertEquals("whisper-server: a clean sealer must pass", emptyList<String>(), sealerViolations(clean))

        val broken = mapOf(
            "forbidden token .open(" to "val plain = SealedBox().open(box, key)\n" + clean,
            "forbidden token .message" to clean + "\nlog(\"x\" + failure.message)",
            "forbidden token .localizedMessage" to clean + "\nlog(failure.localizedMessage)",
            "forbidden token Logger" to "import java.util.logging.Logger\n" + clean,
            "forbidden token println(" to clean + "\nprintln(\"x\")",
            "forbidden token logWorkerLine(" to clean + "\nlogWorkerLine(\"x\")",
            "the sealer must construct SealedBox()" to "val box = Other().seal(keyBytes, plaintext, cap)",
            "the sealer must call .seal(" to "val box = SealedBox().open(keyBytes, plaintext)",
        )
        for ((expected, sample) in broken) {
            val found = sealerViolations(sample)
            assertTrue("whisper-server: the sealer rule must report '$expected' in $found", found.contains(expected))
        }
    }

    @Test
    fun `the real queue worker passes the copy and no-copy write rules`() {
        assertTrue("whisper-server: the queue worker file must exist: ${workerFile.absolutePath}", workerFile.isFile)
        assertEquals(
            "whisper-server: the real queue worker must pass the worker rules",
            emptyList<String>(),
            workerViolations(workerFile.readText()),
        )
    }

    @Test
    fun `the worker rules report a missing copy write and a missing no-copy write, and pass a clean worker`() {
        val clean = "store.completeWithSealed(jobId, outcome.result, sealed)\nstore.complete(jobId, outcome.result)"
        assertEquals("whisper-server: a clean worker must pass", emptyList<String>(), workerViolations(clean))

        val noCopyWrite = "retryingStoreCall(\"complete\", jobId) { store.complete(jobId, outcome.result) }"
        assertTrue(
            "whisper-server: a worker with no copy write must be reported",
            workerViolations(noCopyWrite).contains("the copy write through completeWithSealed is missing"),
        )
        val copyWriteOnly = "store.completeWithSealed(jobId, outcome.result, sealed)"
        assertTrue(
            "whisper-server: a worker with no plain complete call must be reported",
            workerViolations(copyWriteOnly).contains("the no-copy write through complete is missing"),
        )
    }
}
