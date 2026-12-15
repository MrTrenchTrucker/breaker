package dev.breaker.dictation.seal

import java.io.File
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sealed copy vector row, shared with the server and the website. This module re-seals the row's
 * plaintext under the row's fixed ephemeral key and must reproduce the row's box byte for byte, and it
 * must open the row's box. The file is read by path from the repository root, never copied in here.
 */
class SealedCopyVectorTest {

    /** An ephemeral source that returns the same fixed key every call, as a fresh copy. */
    private class FixedEphemeral(private val key: ByteArray) : EphemeralSource {
        override fun next(): ByteArray = key.copyOf()
    }

    /** The vector file, found by walking up from the module folder to the repository root. */
    private fun vectorFile(): File {
        val root = ModuleFiles.findUp(ModuleFiles.moduleRoot, "a settings.gradle.kts") { File(it, "settings.gradle.kts").isFile }
        val file = File(root, "shared/modules/api-contracts/examples/sealed_copy_vector.json")
        assertTrue("shared_seal: the sealed copy vector file must exist: ${file.path}", file.isFile)
        return file
    }

    /** The raw text of one string field of the row, escapes kept. */
    private fun field(text: String, name: String): String {
        val key = text.indexOf("\"" + name + "\"")
        assertTrue("shared_seal: the vector file has no field $name", key >= 0)
        assertTrue("shared_seal: the vector file has the field $name more than once", text.indexOf("\"" + name + "\"", key + 1) < 0)
        val open = text.indexOf('"', text.indexOf(':', key) + 1)
        var index = open + 1
        while (index < text.length && text[index] != '"') {
            index += if (text[index] == '\\') 2 else 1
        }
        assertTrue("shared_seal: the field $name is not closed", index < text.length)
        return text.substring(open + 1, index)
    }

    /** The plain_utf8 field as bytes: its only escape is a backslash before a quote. */
    private fun plainBytes(text: String): ByteArray {
        val decoded = field(text, "plain_utf8").replace("\\\"", "\"")
        assertTrue("shared_seal: the vector plaintext has an escape this reader does not decode", !decoded.contains('\\'))
        assertTrue("shared_seal: the vector plaintext must be ASCII", decoded.all { it.code < 128 })
        return decoded.toByteArray(Charsets.US_ASCII)
    }

    private fun hex(text: String): ByteArray {
        require(text.length % 2 == 0) { "shared_seal: hex text must have an even length" }
        return ByteArray(text.length / 2) { i -> text.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    /** A failure means the module no longer makes the vector's box under the vector's fixed ephemeral key. */
    @Test
    fun `the module sealer reproduces the vector box byte for byte under the fixed ephemeral key`() {
        val text = vectorFile().readText()
        val plain = plainBytes(text)

        assertArrayEquals("shared_seal: the vector plain_hex must be the plain_utf8 bytes", hex(field(text, "plain_hex")), plain)
        val box = SealedBox(DefaultBodyCipher, FixedEphemeral(hex(field(text, "ephemeral_private_hex"))))
            .seal(hex(field(text, "recipient_public_hex")), plain, plain.size)

        assertArrayEquals("shared_seal: the vector box bytes", hex(field(text, "box_hex")), box)
        assertArrayEquals(
            "shared_seal: the box starts with the vector's ephemeral public key",
            hex(field(text, "ephemeral_public_hex")),
            box.copyOfRange(0, 32),
        )
    }

    /** A failure means the module opener does not open the vector's box to the vector's plaintext. */
    @Test
    fun `the module opener opens the vector box to the vector plaintext`() {
        val text = vectorFile().readText()

        assertArrayEquals(
            "shared_seal: the vector box opens to its plain_utf8 bytes",
            plainBytes(text),
            SealedBox().open(hex(field(text, "box_hex")), hex(field(text, "recipient_private_hex"))),
        )
    }

    /** A failure means the vector's sealed_b64 text does not decode to the vector's box bytes. */
    @Test
    fun `the sealed_b64 text of the vector decodes to the vector box and opens to the plaintext`() {
        val text = vectorFile().readText()
        val box = Base64.getDecoder().decode(field(text, "sealed_b64"))

        assertArrayEquals("shared_seal: sealed_b64 must decode to box_hex", hex(field(text, "box_hex")), box)
        assertArrayEquals(
            "shared_seal: the decoded sealed_b64 opens to the plain_utf8 bytes",
            plainBytes(text),
            SealedBox().open(box, hex(field(text, "recipient_private_hex"))),
        )
    }
}
