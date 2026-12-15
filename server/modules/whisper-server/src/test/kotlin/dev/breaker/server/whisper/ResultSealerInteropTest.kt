package dev.breaker.server.whisper

import dev.breaker.dictation.seal.SealedBox
import dev.breaker.server.whisper.worker.BoxResultSealer
import java.io.File
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The interop half of the sealed copy vector. The one fixed row is read from the repository by path,
// so this test and the seal module's test and the website's test open the same bytes. The row's
// values are read here, never copied in.
internal class ResultSealerInteropTest {

    private val accountId: Long = 7L
    private val forwardId: String = UUID(1L, 1L).toString()

    /** The vector file, found by walking up from the module folder to the repository root. */
    private fun vectorFile(): File {
        var folder: File? = File("").absoluteFile
        while (folder != null && !File(folder, "settings.gradle.kts").isFile) {
            folder = folder.parentFile
        }
        val root = folder ?: error("whisper-server: no folder with settings.gradle.kts at or above the test folder")
        val file = File(root, "shared/modules/api-contracts/examples/sealed_copy_vector.json")
        assertTrue("whisper-server: the sealed copy vector file must exist: ${file.path}", file.isFile)
        return file
    }

    /** The raw text of one string field of the row, escapes kept. */
    private fun field(text: String, name: String): String {
        val key = text.indexOf("\"" + name + "\"")
        assertTrue("whisper-server: the vector file has no field $name", key >= 0)
        assertTrue("whisper-server: the vector file has the field $name more than once", text.indexOf("\"" + name + "\"", key + 1) < 0)
        val open = text.indexOf('"', text.indexOf(':', key) + 1)
        var index = open + 1
        while (index < text.length && text[index] != '"') {
            index += if (text[index] == '\\') 2 else 1
        }
        assertTrue("whisper-server: the field $name is not closed", index < text.length)
        return text.substring(open + 1, index)
    }

    /** The plain_utf8 field as text: its only escape is a backslash before a quote. */
    private fun plainText(text: String): String {
        val decoded = field(text, "plain_utf8").replace("\\\"", "\"")
        assertTrue("whisper-server: the vector plaintext has an escape this reader does not decode", !decoded.contains('\\'))
        assertTrue("whisper-server: the vector plaintext must be ASCII", decoded.all { it.code < 128 })
        return decoded
    }

    private fun hex(text: String): ByteArray {
        require(text.length % 2 == 0) { "whisper-server: hex text must have an even length" }
        return ByteArray(text.length / 2) { i -> text.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    /** A failure means the module opener does not open the vector's own box to the vector's plaintext. */
    @Test
    fun `the module opener opens the vector box to the vector plaintext and its base64 text decodes to the box`() {
        val text = vectorFile().readText()
        val plain = plainText(text).toByteArray(Charsets.US_ASCII)
        val recipientPrivate = hex(field(text, "recipient_private_hex"))
        val box = hex(field(text, "box_hex"))

        assertArrayEquals("whisper-server: the vector box opens to its plaintext", plain, SealedBox().open(box, recipientPrivate))
        assertArrayEquals(
            "whisper-server: the vector sealed_b64 text decodes to box_hex",
            box,
            Base64.getDecoder().decode(field(text, "sealed_b64")),
        )
    }

    /** A failure means the server's own sealing path does not make a copy the module opener opens to the same plaintext. */
    @Test
    fun `a copy sealed by the server path to the vector key opens with the module opener to the vector plaintext, with a box of plaintext plus 48 bytes`() {
        val text = vectorFile().readText()
        val plain = plainText(text)
        val recipientPublic = hex(field(text, "recipient_public_hex"))
        val recipientPrivate = hex(field(text, "recipient_private_hex"))
        val lines = ArrayList<String>()
        val sealer = BoxResultSealer(newForwardId = { forwardId }, log = { line -> lines.add(line) })

        val made = checkNotNull(
            sealer.sealFor(accountId, Base64.getEncoder().encodeToString(recipientPublic), plain),
        ) { "whisper-server: the server path refused to seal the vector plaintext" }
        val box = Base64.getDecoder().decode(made.sealedB64)

        assertEquals("whisper-server: the copy keeps the forward id it was given", forwardId, made.forwardId)
        assertEquals("whisper-server: the copy keeps the account id it was given", accountId, made.accountId)
        assertEquals("whisper-server: the copy's box is the plaintext plus 48 bytes", plain.toByteArray(Charsets.UTF_8).size + 48, box.size)
        assertArrayEquals(
            "whisper-server: the module opener opens the server copy to the vector plaintext",
            plain.toByteArray(Charsets.US_ASCII),
            SealedBox().open(box, recipientPrivate),
        )
        assertTrue("whisper-server: a clean seal writes no log line, saw $lines", lines.isEmpty())
    }
}
