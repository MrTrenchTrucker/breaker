package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.updater.HeldOffer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The kept offer's file, over a real temporary folder. */
class HeldOfferFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun folder(): File = File(tmp.root, "updater")

    private fun file(): File = File(folder(), "update-held-offer")

    private fun offer(notes: String = "notes", code: Long = 7L, version: String = "1.4.2"): HeldOffer =
        HeldOffer(ReleaseInfo(version, "https://example.test/a.apk", "aa", "bb", notes), code)

    @Test
    fun `an offer reads back whole from a second store over the same folder`() {
        val kept = offer(notes = "line one\nline two\r\n\u00e9 \"quoted\" = \\ end\n", code = 999_999_999_999_999_999L)
        HeldOfferFile(folder()).save(kept)
        assertEquals("held file: every field reads back", kept, HeldOfferFile(folder()).load())
    }

    @Test
    fun `empty notes read back`() {
        HeldOfferFile(folder()).save(offer(notes = ""))
        assertEquals("held file: empty notes read back", offer(notes = ""), HeldOfferFile(folder()).load())
    }

    @Test
    fun `nothing saved reads as nothing and a clear of nothing is quiet`() {
        val store = HeldOfferFile(folder())
        assertNull("held file: a missing file is nothing", store.load())
        store.clear()
        assertNull("held file: a clear of nothing leaves nothing", store.load())
    }

    @Test
    fun `a newer offer replaces the one before it and leaves no temporary file`() {
        val store = HeldOfferFile(folder())
        store.save(offer(code = 7L))
        store.save(offer(code = 8L, version = "1.5.0"))
        assertEquals("held file: the second offer is kept", offer(code = 8L, version = "1.5.0"), store.load())
        assertEquals("held file: one file lies in the folder", listOf("update-held-offer"), folder().list()!!.toList())
    }

    @Test
    fun `a clear removes the offer`() {
        val store = HeldOfferFile(folder())
        store.save(offer())
        assertNotNull("held file: the offer is there first", store.load())
        store.clear()
        assertNull("held file: a cleared offer is gone", store.load())
        assertFalse("held file: the file is gone", file().exists())
    }

    @Test
    fun `every changed form of the file reads as nothing`() {
        HeldOfferFile(folder()).save(offer())
        val good: String = file().readText()
        val lines: List<String> = good.split("\n")
        fun with(index: Int, text: String): String = lines.mapIndexed { i, line -> if (i == index) text else line }.joinToString("\n")
        val bad: Map<String, String> = linkedMapOf(
            "empty" to "",
            "other text" to "garbage",
            "another first line" to with(0, "breaker-held-offer-2"),
            "a code with a sign" to with(1, "+7"),
            "a code with a leading zero" to with(1, "07"),
            "a code of zero" to with(1, "0"),
            "a negative code" to with(1, "-7"),
            "a code that is no number" to with(1, "seven"),
            "a field that is not base64" to with(2, "***"),
            "a blank version" to with(2, ""),
            "a field that is not UTF-8" to with(6, "/w=="),
            "a missing line" to lines.dropLast(1).joinToString("\n"),
            "a line too many" to good + "\n",
            "a carriage return" to good.replace("\n", "\r\n"),
        )
        for ((label, text) in bad) {
            assertTrue("held file: the form \"$label\" did not change the file", text != good)
            file().writeText(text)
            assertNull("held file: the form \"$label\" must read as nothing", HeldOfferFile(folder()).load())
        }
        file().writeText(good)
        assertEquals("held file: the unchanged text reads back", offer(), HeldOfferFile(folder()).load())
    }

    @Test
    fun `an offer too large for the file is not kept and removes the one before it`() {
        val store = HeldOfferFile(folder())
        store.save(offer(code = 7L))
        store.save(offer(notes = "n".repeat(262_144), code = 8L))
        assertNull("held file: neither offer is kept", store.load())
    }

    @Test
    fun `a file over the cap reads as nothing`() {
        // Built by hand as a well-formed offer, so only its size can refuse it.
        val store = HeldOfferFile(folder())
        store.save(offer(notes = ""))
        val notes: String = java.util.Base64.getEncoder().encodeToString(ByteArray(262_144) { 'n'.code.toByte() })
        file().writeText(file().readText() + notes)
        assertNull("held file: a file over the cap is nothing", store.load())
    }

    @Test
    fun `an offer that cannot be written is dropped quietly with the one before it`() {
        val store = HeldOfferFile(folder())
        store.save(offer(code = 7L))
        // A filled folder in the place of the temporary file makes the write fail.
        assertTrue(File(folder(), "update-held-offer.tmp/inside").mkdirs())
        store.save(offer(code = 8L))
        assertNull("held file: the replaced offer is not shown", store.load())
    }

    @Test
    fun `a folder that is a file throws from no call`() {
        val blocked: File = tmp.newFile("blocked")
        val store = HeldOfferFile(blocked)
        store.save(offer())
        store.clear()
        assertNull("held file: nothing is kept", store.load())
    }
}
