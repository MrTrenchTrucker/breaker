package dev.breaker.dictation.crypto

import dev.breaker.dictation.seal.SealedBox
import dev.breaker.shared.api.sync.SyncBodyCodec
import dev.breaker.shared.api.sync.SyncSource
import java.io.File
import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

/**
 * The server's sealed copy through the phone's real conversion ([RecordKeysImpl.convertSealed]),
 * with the shared sealed copy vector read from the repository by path. The vault holds the vector's
 * recipient private key. Boxes over other forms of the same result are refused.
 */
class ServerSealedCopyTest : CryptoServiceTestFixture() {

    /** The vector file, found by walking up from the module folder to the repository root. */
    private fun vectorText(): String {
        val start = File("").absoluteFile
        val root = generateSequence(start) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("android_crypto: no folder with settings.gradle.kts at or above $start")
        val file = File(root, "shared/modules/api-contracts/examples/sealed_copy_vector.json")
        assertTrue("android_crypto: the sealed copy vector file must exist: ${file.path}", file.isFile)
        return file.readText()
    }

    /** One string field of the row. Its only escape is a backslash before a quote. */
    private fun field(text: String, name: String): String {
        val key = text.indexOf("\"" + name + "\"")
        assertTrue("android_crypto: the vector file has no field $name", key >= 0)
        assertTrue("android_crypto: the vector file has the field $name more than once", text.indexOf("\"" + name + "\"", key + 1) < 0)
        val open = text.indexOf('"', text.indexOf(':', key) + 1)
        var index = open + 1
        while (index < text.length && text[index] != '"') {
            index += if (text[index] == '\\') 2 else 1
        }
        assertTrue("android_crypto: the field $name is not closed", index < text.length)
        val decoded = text.substring(open + 1, index).replace("\\\"", "\"")
        assertTrue("android_crypto: the field $name has an escape this reader does not decode", !decoded.contains('\\'))
        return decoded
    }

    private fun vault(row: String) = MemoryVault(dekBytes, hex(field(row, "recipient_private_hex")), 1)

    private fun port(vault: MemoryVault, nonces: NonceSource) =
        RecordKeysImpl(AccountKeyServiceImpl(nonces, { size -> ByteArray(size) }, SealedBoxOpener()), vault)

    /** A box over [plain] for the vector's recipient, made by the shared sealer. */
    private fun boxOver(row: String, plain: String): ByteArray {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        return SealedBox().seal(hex(field(row, "recipient_public_hex")), bytes, bytes.size)
    }

    private fun assertRefused(row: String, plain: String, what: String) {
        val box = boxOver(row, plain)
        assertArrayEquals(
            "android_crypto: $what: the control box must open to the control text",
            plain.toByteArray(Charsets.UTF_8),
            SealedBox().open(box, hex(field(row, "recipient_private_hex"))),
        )
        val nonces = CountingNonces(nonceOne)
        val vault = vault(row)
        assertNull("android_crypto: $what must not convert", port(vault, nonces).convertSealed(clientA, box))
        assertEquals("android_crypto: $what must take no nonce", 0, nonces.calls)
        assertTrue("android_crypto: $what: the key holder must be wiped", vault.everyHolderWiped())
    }

    @Test
    fun `the vector box converts to a record that opens to the plaintext bytes and the strict decoder reads it`() {
        val row = vectorText()
        val vault = vault(row)
        val port = port(vault, CountingNonces(nonceOne))

        val record = port.convertSealed(clientA, hex(field(row, "box_hex")))
        assertNotNull("android_crypto: the server's sealed copy must convert", record)
        val opened = port.open(clientA, record!!.keyVersion, record.encrypted)
        assertNotNull("android_crypto: the converted record must open", opened)
        assertArrayEquals(
            "android_crypto: the record holds other bytes than the sealed plaintext",
            field(row, "plain_utf8").toByteArray(Charsets.UTF_8),
            opened,
        )

        val body = SyncBodyCodec.decodeStrictServerBody(opened!!)
        val answerText = field(row, "agent_result_utf8").substringAfter("{\"text\":\"").substringBefore("\",\"segments\"")
        val seconds = field(row, "service_answer_utf8").substringAfter("\"duration\":").substringBefore(",").toDouble()
        assertEquals("android_crypto: text", answerText, body.text)
        assertEquals("android_crypto: source", SyncSource.SERVER, body.source)
        assertEquals("android_crypto: model", "server", body.model)
        assertEquals("android_crypto: duration_ms", (seconds * 1000.0).roundToLong(), body.durationMs)
        assertEquals("android_crypto: created_at", Instant.parse(field(row, "created_at_utf8")).toEpochMilli(), body.createdAtMs)
        assertTrue("android_crypto: every key holder must be wiped", vault.everyHolderWiped())
    }

    @Test
    fun `a box sealed over the vector plaintext converts, as the control of the refusals`() {
        val row = vectorText()
        val box = boxOver(row, field(row, "plain_utf8"))
        assertNotNull(
            "android_crypto: the control box must convert",
            port(vault(row), CountingNonces(nonceOne)).convertSealed(clientA, box),
        )
    }

    @Test
    fun `a box over the agent answer itself is refused`() {
        val row = vectorText()
        assertRefused(row, field(row, "agent_result_utf8"), "the raw answer form")
    }

    @Test
    fun `a box whose body has two fields swapped is refused`() {
        val row = vectorText()
        val plain = field(row, "plain_utf8")
        val swapped = plain.replace("\"source\":\"server\",\"model\":\"server\"", "\"model\":\"server\",\"source\":\"server\"")
        assertNotEquals("android_crypto: the swap must change the body", plain, swapped)
        assertRefused(row, swapped, "swapped fields")
    }

    @Test
    fun `a box whose body misses a field is refused`() {
        val row = vectorText()
        val plain = field(row, "plain_utf8")
        val missing = plain.replace(Regex(",\"duration_ms\":[0-9]+"), "")
        assertNotEquals("android_crypto: the removal must change the body", plain, missing)
        assertRefused(row, missing, "a missing field")
    }

    @Test
    fun `a box whose body says source local is refused`() {
        val row = vectorText()
        val plain = field(row, "plain_utf8")
        val local = plain.replace("\"source\":\"server\"", "\"source\":\"local\"")
        assertNotEquals("android_crypto: the change must change the body", plain, local)
        assertRefused(row, local, "source local")
    }
}
