package dev.breaker.shared.infopages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's reader, held to the golden files that also hold the website's reader. */
class InfoPagesGoldenTest {

    private val exists: (String) -> Boolean = { it != "absent" }

    private fun refusalOf(text: String, platform: InfoPlatform): Pair<InfoPagesError, String?>? = try {
        InfoPages.parse(text, platform, exists)
        null
    } catch (refusal: InfoPagesException) {
        refusal.reason to refusal.sectionId
    }

    @Test
    fun `the golden source gives the golden sections of each platform`() {
        val source = GoldenFiles.read("good.txt")
        for ((platform, file) in listOf(InfoPlatform.APP to "good.app.txt", InfoPlatform.WEB to "good.web.txt")) {
            val written = GoldenFiles.written(InfoPages.parse(source, platform, exists))
            assertEquals("the sections of $platform", GoldenFiles.read(file), written)
        }
    }

    @Test
    fun `every refused source is refused with its reason and its section for both platforms`() {
        val cases = GoldenFiles.refused()
        assertTrue("the golden file of the refused sources is not read", cases.size > 25)
        for (platform in InfoPlatform.entries) {
            for (case in cases) {
                assertEquals("${case.name} ($platform)", case.reason to case.sectionId, refusalOf(case.text, platform))
            }
        }
    }

    @Test
    fun `every reason but the missing source has a refused source`() {
        val reasons = GoldenFiles.refused().map { it.reason }.toSet()
        assertEquals(InfoPagesError.entries.toSet() - InfoPagesError.MISSING_SOURCE, reasons)
    }

    @Test
    fun `line ends of another system and a byte order mark are refused`() {
        val good = GoldenFiles.read("good.txt")
        assertEquals(InfoPagesError.BAD_HEADER to "first\r", refusalOf(good.replace("\n", "\r\n"), InfoPlatform.APP))
        assertEquals(InfoPagesError.BAD_HEADER to null, refusalOf(Char(0xFEFF) + good, InfoPlatform.APP))
    }

    @Test
    fun `the refusal says the reason and the section in its message`() {
        assertEquals("info pages: BAD_ID in the section \"A\"", InfoPagesException(InfoPagesError.BAD_ID, "A").message)
        assertEquals("info pages: MISSING_SOURCE", InfoPagesException(InfoPagesError.MISSING_SOURCE, null).message)
    }
}
