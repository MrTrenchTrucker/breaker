package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/* A long license text is drawn in pieces: no label holds more than the limit, and no word and no line is lost. */
class AboutLicencePiecesTest {

    private val longest = "tools/sherpa-asr/licenses/onnxruntime.ThirdPartyNotices.txt"

    private fun textOf(file: String): String {
        val found = File("../app/src/main/assets/notices/$file")
        assertTrue("about licence pieces: no text at ${found.absolutePath}", found.isFile)
        return found.readText()
    }

    private fun opened(text: String): AboutLicences = AboutLicences(open = true, shown = longest, text = text)

    @Test
    fun `a cut takes the place of a line end, and only a line over the limit is cut inside`() {
        val cases = listOf(
            "" to listOf(""),
            "abcde" to listOf("abcde"),
            "abc\nde" to listOf("abc", "de"),
            "abcde\nfg" to listOf("abcde", "fg"),
            "ab\ncd\nef" to listOf("ab\ncd", "ef"),
            "abcdefgh" to listOf("abcde", "fgh"),
            "abcdefg\nhijk" to listOf("abcde", "fg", "hijk"),
            "ab\n\n\ncdef" to listOf("ab\n\n", "cdef"),
            "\nabcdefg" to listOf("", "abcde", "fg"),
        )
        for ((text, pieces) in cases) assertEquals("'$text'", pieces, licencePieces(text, 5))
    }

    @Test
    fun `every license text of the app keeps all its lines, and no piece is over the limit`() {
        for (license in AboutLayout.LICENSES) {
            val text = textOf(license.file)
            val pieces = licencePieces(text)
            assertEquals(license.file, text, pieces.joinToString("\n"))
            assertTrue(license.file, pieces.all { it.length <= 4_000 })
        }
        assertTrue("the longest text is one piece", licencePieces(textOf(longest)).size > 80)
    }

    @Test
    fun `the page draws the first piece, and the host gets the others in order with ids of their own`() {
        val text = textOf(longest)
        val licences = opened(text)
        val first = AboutScreen().also { it.licences = licences }.render().nodes.filterIsInstance<Label>().filter { it.id.startsWith("about.licence.text") }
        val later = laterPieces(licences)
        assertEquals(listOf("about.licence.text"), first.map { it.id })
        assertEquals(List(later.size) { "about.licence.text.${it + 1}" }, later.map { it.id })
        assertEquals(text, (first + later).joinToString("\n") { it.text })
        for (piece in later) assertEquals(Label(piece.id, piece.text, TypeRole.BODY, PaletteSlot.TEXT_MUTED), piece)
    }

    @Test
    fun `a short text and a closed list have no later piece`() {
        for (licences in listOf(AboutLicences(), AboutLicences(open = true), opened("short"))) {
            assertEquals(emptyList<Label>(), laterPieces(licences))
        }
    }

    @Test
    fun `the taps the host takes away from the main thread are those of the licences only`() {
        for (action in listOf("LICENCES", "LICENCE:NOTICE", "LICENCE:$longest")) assertTrue(action, AboutActions.isLicence(action))
        for (action in listOf("CHECK", "INSTALL", "UPDATE_MODEL", "UPDATE_PHRASES", "OPEN:LICENCE:NOTICE", "LICENCE", "")) {
            assertFalse(action, AboutActions.isLicence(action))
        }
    }
}
