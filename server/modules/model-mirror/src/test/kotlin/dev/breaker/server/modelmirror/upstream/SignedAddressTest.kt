package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.MirrorFailure
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The address a download is sent on to is signed: whoever reads it in a log can fetch the file with it. So it is in no
 * failure, no printed line and no log record, whatever goes wrong.
 */
class SignedAddressTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val github = FakeGitHub()
    private val bytes = assetBytes(1000)
    private val asset = assetOf(5, bytes.size)
    private val signed = FakeGitHub.signedUrl(asset.id)

    @After
    fun stop() = github.close()

    /** Everything a failure can say: itself, its causes and what was suppressed on the way. */
    private fun textOf(failure: Throwable): String = failure.stackTraceToString() + failure

    /** What [block] prints or logs. */
    private fun outputOf(block: () -> Unit): String {
        val printed = ByteArrayOutputStream()
        val records = CopyOnWriteArrayList<String>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records.add("${record.message} ${record.parameters?.toList()} ${record.thrown?.stackTraceToString()}")
            }
            override fun flush() = Unit
            override fun close() = Unit
        }
        val out = System.out
        val err = System.err
        val stream = PrintStream(printed, true, Charsets.UTF_8)
        val root = Logger.getLogger("")
        root.addHandler(handler)
        System.setOut(stream)
        System.setErr(stream)
        try {
            block()
        } finally {
            System.setOut(out)
            System.setErr(err)
            root.removeHandler(handler)
        }
        return printed.toString(Charsets.UTF_8) + records.joinToString("\n")
    }

    private fun assertSilent(what: String, http: UpstreamHttp = github) {
        val target = folder.root.toPath().resolve("model.part")
        lateinit var failure: MirrorFailure
        val output = outputOf {
            failure = assertThrows(what, MirrorFailure::class.java) { AssetDownload(http).download(asset, target) }
        }
        assertFalse("the failure of $what shows the signature", textOf(failure).contains(SECRET))
        assertEquals("the failure of $what carries another one", null, failure.cause)
        assertEquals("the text of $what", failure.reason.name, failure.message)
        assertFalse("the output of $what shows the signature: $output", output.contains(SECRET))
    }

    @Test
    fun `no failure of a download shows the signed address`() {
        val answers = mapOf(
            "a 403" to Reply(403, bytes),
            "a 404" to Reply(404, bytes),
            "a 500" to Reply(500),
            "a cut body" to Reply(200, bytes, sending = Sending.CUT),
            "no answer" to Reply(200, bytes, sending = Sending.NO_ANSWER),
            "a body that is too long" to Reply(200, bytes + 1),
            "a redirect to another host" to FakeGitHub.redirect("https://example.com/file?${FakeGitHub.SIGNATURE}"),
            "a redirect that is no address" to FakeGitHub.redirect("https://[?${FakeGitHub.SIGNATURE}"),
        )
        for ((what, reply) in answers) {
            github.download(asset.id, reply)
            assertSilent(what)
            assertEquals("the signed address was asked for $what", signed, github.urls.last())
        }
    }

    @Test
    fun `a failure of the client that names the address does not get through`() {
        // The platform's own exceptions do this: "Server returned HTTP response code: 500 for URL: ...".
        val naming = listOf(IOException("for URL: $signed"), IllegalArgumentException("bad: $signed"))
        for (thrown in naming) {
            assertSilent("a ${thrown.javaClass.simpleName}") { request ->
                if (request.url == signed) throw thrown
                github.download(asset.id, Reply(200))
                github.get(request)
            }
        }
    }

    @Test
    fun `a request and an answer do not print the address`() {
        val request = upstreamRequest(signed, emptyMap())
        val answer = UpstreamAnswer(302, mapOf("location" to signed), bytes.inputStream())

        assertTrue("the request holds it", request.url.contains(SECRET))
        assertFalse(request.toString(), request.toString().contains(SECRET))
        assertFalse(answer.toString(), answer.toString().contains(SECRET))
    }

    @Test
    fun `a download that works prints and logs nothing`() {
        github.download(asset.id, Reply(200, bytes))
        val target = folder.root.toPath().resolve("model.part")

        val output = outputOf { AssetDownload(github).download(asset, target) }

        assertEquals("", output)
        assertEquals(bytes.size.toLong(), Files.size(target))
    }

    @Test
    fun `the listening of this test hears a line and a record`() {
        val output = outputOf {
            println("printed $SECRET")
            Logger.getLogger("some.other.part").warning("logged $SECRET")
        }

        assertTrue(output, output.contains("printed $SECRET"))
        assertTrue(output, output.contains("logged $SECRET"))
    }

    private companion object {
        const val SECRET = "SIGNEDSECRET"
    }
}
