package dev.breaker.server.whisper

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Source-text rules for the sealed forward. Each rule has a test on the real files and a proof test that
// runs the same rule on a sample that breaks it and on a clean one, so a rule that cannot report is seen.
// Same scan style as SourceScanTest.kt: the module folder is the working directory.
internal class SealedForwardSourceScanTest {

    private val sourceRoot = File("src/main/kotlin/dev/breaker/server/whisper")

    /** The text of one source file below the source root; the file must exist and hold text. */
    private fun read(relative: String): String {
        val file = sourceRoot.resolve(relative)
        assertTrue("whisper-server: the source file must exist: ${file.absolutePath}", file.isFile)
        val text = file.readText()
        assertTrue("whisper-server: the source file must hold text: ${file.absolutePath}", text.isNotBlank())
        return text
    }

    /** The text with each run of whitespace (spaces, tabs, line breaks) squeezed to one space. */
    private fun squeeze(text: String): String =
        text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /** The text without its comment lines: every line whose trimmed text starts with a double slash is dropped. */
    private fun codeOnly(text: String): String =
        text.lines().filter { !it.trim().startsWith("//") }.joinToString("\n")

    // Rule 1: the loop never touches the sealed text, so it cannot write it to a log line.
    private fun loopViolations(text: String): List<String> =
        if (text.contains("sealedB64")) listOf("the loop names sealedB64") else emptyList()

    // Rule 2: the adapter discards the answer body and never reads it as text or bytes.
    private fun adapterBodyViolations(text: String): List<String> {
        val violations = ArrayList<String>()
        if (!text.contains("BodyHandlers.discarding()")) {
            violations.add("the adapter does not discard the answer body")
        }
        for (reader in listOf("BodyHandlers.ofString", "BodyHandlers.ofByteArray")) {
            if (text.contains(reader)) {
                violations.add("the adapter reads the answer body with $reader")
            }
        }
        return violations
    }

    // Rule 3: the forward files never read an exception message and never print.
    private fun messageOrPrintViolations(text: String): List<String> =
        listOf(".message", ".localizedMessage", "println(").filter { text.contains(it) }.map { "contains $it" }

    // Rule 4: main builds the forward through the builder and launches it as a child of the worker job.
    // The text is the squeezed text of main(), so a launch split over several lines is still found.
    private fun mainViolations(squeezedMain: String): List<String> {
        val violations = ArrayList<String>()
        if (!squeezedMain.contains("buildSealedForwardLoop(db, config)")) {
            violations.add("main does not build the forward with buildSealedForwardLoop(db, config)")
        }
        if (!squeezedMain.contains("workerScope.launch(workerJob) { sealedForwardLoop.run() }")) {
            violations.add("main does not launch the forward as a child of the worker job")
        }
        return violations
    }

    // Rule 5: the service key goes only to the X-Service-Key header. Every line that names serviceKey is
    // the constructor value, the require that refuses a blank key, or the header line itself.
    private fun keyViolations(text: String): List<String> {
        val violations = ArrayList<String>()
        val headers = text.split("X-Service-Key").size - 1
        if (headers != 1) {
            violations.add("X-Service-Key must appear once, found $headers")
        }
        for (line in text.lines()) {
            val allowed = line.contains("X-Service-Key") ||
                line.contains("private val serviceKey: String") ||
                line.contains("require(serviceKey.isNotBlank())")
            if (line.contains("serviceKey") && !allowed) {
                violations.add("serviceKey outside the constructor, the require and the header: ${line.trim()}")
            }
        }
        return violations
    }

    // Rule 6: the adapter never follows a redirect. The builder must name the policy
    // explicitly, so a client that would follow, or a missing line, is seen in the text.
    private fun redirectViolations(text: String): List<String> =
        if (text.contains("HttpClient.Redirect.NEVER")) emptyList()
        else listOf("the adapter builder does not name HttpClient.Redirect.NEVER")

    @Test
    fun `the forward loop never names the sealed text`() {
        val text = read("worker/SealedForwardLoop.kt")
        assertTrue("whisper-server: the loop file must define SealedForwardLoop", text.contains("internal class SealedForwardLoop"))
        assertEquals("whisper-server: the loop must not name the sealed text", emptyList<String>(), loopViolations(text))
    }

    @Test
    fun `the sealed-text rule reports a sample that names the sealed text and passes one that counts rows`() {
        assertEquals(
            "whisper-server: the sealed-text rule must report a sample that names it",
            listOf("the loop names sealedB64"),
            loopViolations("val text = copy.sealedB64"),
        )
        assertEquals(
            "whisper-server: the sealed-text rule must pass a clean sample",
            emptyList<String>(),
            loopViolations("val n = outbox.count()"),
        )
    }

    @Test
    fun `the adapter discards the answer body and reads no text or bytes from it`() {
        val text = read("worker/HttpSealedHandOff.kt")
        assertTrue("whisper-server: the adapter file must define HttpSealedHandOff", text.contains("internal class HttpSealedHandOff"))
        assertEquals("whisper-server: the adapter must discard the body", emptyList<String>(), adapterBodyViolations(text))
    }

    @Test
    fun `the adapter rule reports a sample that reads the body and passes one that discards it`() {
        val reads = adapterBodyViolations("val response = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())")
        assertTrue("whisper-server: the adapter rule must report a body read: $reads", reads.any { it.contains("BodyHandlers.ofString") })
        val bytes = adapterBodyViolations("val response = client.sendAsync(request, BodyHandlers.ofByteArray())")
        assertTrue("whisper-server: the adapter rule must report a byte body read: $bytes", bytes.any { it.contains("BodyHandlers.ofByteArray") })
        assertEquals(
            "whisper-server: the adapter rule must pass a sample that discards the body",
            emptyList<String>(),
            adapterBodyViolations("val response = client.sendAsync(request, HttpResponse.BodyHandlers.discarding())"),
        )
    }

    @Test
    fun `the forward files never read an exception message and never print`() {
        for (relative in listOf("worker/SealedForwardLoop.kt", "worker/HttpSealedHandOff.kt")) {
            assertEquals(
                "whisper-server: $relative must not read a message or print",
                emptyList<String>(),
                messageOrPrintViolations(read(relative)),
            )
        }
    }

    @Test
    fun `the message and print rule reports a sample with either token and passes a clean one`() {
        assertEquals(
            "whisper-server: a message read must be reported",
            listOf("contains .message"),
            messageOrPrintViolations("val text = failure.message"),
        )
        assertEquals(
            "whisper-server: a localized message read must be reported",
            listOf("contains .localizedMessage"),
            messageOrPrintViolations("val text = failure.localizedMessage"),
        )
        assertEquals(
            "whisper-server: a print must be reported",
            listOf("contains println("),
            messageOrPrintViolations("println(\"x\")"),
        )
        assertEquals(
            "whisper-server: a clean sample must pass",
            emptyList<String>(),
            messageOrPrintViolations("val name = failure::class.simpleName"),
        )
    }

    @Test
    fun `main builds the forward through the builder and launches it as a child of the worker job`() {
        val text = read("WhisperServer.kt")
        val main = text.indexOf("fun main()")
        assertTrue("whisper-server: WhisperServer.kt must define fun main()", main >= 0)
        assertEquals(
            "whisper-server: main must wire the forward as a child of the worker job",
            emptyList<String>(),
            mainViolations(squeeze(codeOnly(text.substring(main)))),
        )
    }

    @Test
    fun `the main rule reports a main without the launch or with it commented out and passes one whose launch is split over lines`() {
        val missingLaunch = mainViolations(squeeze("fun main() {\n    val sealedForwardLoop = buildSealedForwardLoop(db, config)\n}"))
        assertEquals("whisper-server: a main without the launch must be reported once", 1, missingLaunch.size)
        val commentedLaunch = mainViolations(
            squeeze(
                codeOnly(
                    "fun main() {\n    val sealedForwardLoop = buildSealedForwardLoop(db, config)\n" +
                        "    // workerScope.launch(workerJob) { sealedForwardLoop.run() }\n}",
                ),
            ),
        )
        assertEquals("whisper-server: a main whose launch line is commented out must be reported once", 1, commentedLaunch.size)
        val splitLaunch = mainViolations(
            squeeze(
                "fun main() {\n    val sealedForwardLoop = buildSealedForwardLoop(db, config)\n" +
                    "    workerScope.launch(workerJob) {\n        sealedForwardLoop.run()\n    }\n}",
            ),
        )
        assertEquals("whisper-server: a launch split over lines must pass once squeezed", emptyList<String>(), splitLaunch)
    }

    @Test
    fun `the service key goes only to the X-Service-Key header`() {
        val text = read("worker/HttpSealedHandOff.kt")
        assertTrue("whisper-server: the adapter must take the key as its constructor value", text.contains("private val serviceKey: String"))
        assertEquals(
            "whisper-server: the key must reach only the header; serviceKey is expected on three lines, " +
                "the constructor value, the blank-key check (the require) and the header line",
            emptyList<String>(),
            keyViolations(text),
        )
    }

    @Test
    fun `the key rule reports a key in a log line or a second header and passes the constructor, the require and the header`() {
        val leak = keyViolations("    log(\"sent with \$serviceKey\")")
        assertTrue("whisper-server: a key in a log line must be reported: $leak", leak.any { it.contains("serviceKey outside") })
        val twoHeaders = keyViolations("    .header(\"X-Service-Key\", serviceKey)\n    .header(\"X-Service-Key\", serviceKey)")
        assertTrue("whisper-server: a second X-Service-Key must be reported: $twoHeaders", twoHeaders.any { it.contains("must appear once") })
        assertEquals(
            "whisper-server: the constructor, the require and the one header must pass",
            emptyList<String>(),
            keyViolations(
                "    private val serviceKey: String,\n" +
                    "        require(serviceKey.isNotBlank()) { \"x\" }\n" +
                    "        .header(\"X-Service-Key\", serviceKey)",
            ),
        )
    }

    @Test
    fun `the adapter builder names the redirect policy, so a redirect answer is never followed`() {
        val text = read("worker/HttpSealedHandOff.kt")
        assertTrue("whisper-server: the adapter file must define HttpSealedHandOff", text.contains("internal class HttpSealedHandOff"))
        assertEquals(
            "whisper-server: the builder must name the redirect policy",
            emptyList<String>(),
            redirectViolations(text),
        )
    }

    @Test
    fun `the redirect rule reports a builder that omits the policy and passes one that names it`() {
        val omitted = redirectViolations("HttpClient.newBuilder().connectTimeout(connectTimeout).build()")
        assertEquals(
            "whisper-server: a builder without the policy must be reported once",
            listOf("the adapter builder does not name HttpClient.Redirect.NEVER"),
            omitted,
        )
        assertEquals(
            "whisper-server: a builder that names the policy must pass",
            emptyList<String>(),
            redirectViolations("HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build()"),
        )
    }
}
