package dev.breaker.dictation.ui.screen.howitworks

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * A picture of the How it works page takes the place its slot had, so it stands under its own heading. Putting it
 * there needs the platform, so the source is read as text, and each rule is shown to fire on an edited copy.
 */
class PicturePlaceRuleTest {

    private val pictures: String by lazy {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/InfoPictures.kt")
        assertTrue("picture place: no source at ${file.absolutePath}", file.isFile)
        file.readText()
    }

    private fun problemsIn(text: String): List<String> {
        val code = COMMENT.replace(text, "").replace(SPACES, " ")
        val read = READS_PLACE.findAll(code).toList()
        val takenOut = code.indexOf("parent.removeView")
        val place = read.singleOrNull()?.groupValues?.get(1)
        val given = PUTS_IN.findAll(code).map { it.groupValues[1] }.toList()
        return listOfNotNull(
            "the place is not read from the slot, once".takeUnless { place != null },
            "the place is read after the slot was taken out".takeIf { place != null && takenOut in 0 until read.single().range.first },
            "the slot is not taken out".takeIf { takenOut < 0 },
            "the picture does not get the place of its slot"
                .takeUnless { given == listOf(place) && code.split(".addView(").size == 2 },
        )
    }

    private fun planted(part: String, other: String): String {
        assertEquals("picture place: not exactly once: $part", 1, pictures.split(part).size - 1)
        return pictures.replace(part, other)
    }

    @Test
    fun `a picture gets the place its slot had`() {
        assertEquals(emptyList<String>(), problemsIn(pictures))
    }

    @Test
    fun `each rule fires on an edited copy`() {
        val put = "parent.addView(picture, index, params)"
        val notItsPlace = listOf("the picture does not get the place of its slot")
        assertEquals("the first place", notItsPlace, problemsIn(planted(put, "parent.addView(picture, 0, params)")))
        assertEquals("the last place", notItsPlace, problemsIn(planted(put, "parent.addView(picture, params)")))
        assertEquals("another place", notItsPlace, problemsIn(planted(put, "parent.addView(picture, index + 1, params)")))
        assertEquals("a second time", notItsPlace, problemsIn(planted(put, "$put\n        root.addView(picture)")))

        val read = "val index = parent.indexOfChild(slot)"
        assertEquals(
            "read too late",
            listOf("the place is read after the slot was taken out"),
            problemsIn(planted("$read\n        parent.removeViewAt(index)", "parent.removeView(slot)\n        $read")),
        )
        assertEquals(
            "not read from the slot",
            listOf("the place is not read from the slot, once") + notItsPlace,
            problemsIn(planted(read, "val index = 0")),
        )
        assertEquals("the slot stays", listOf("the slot is not taken out"), problemsIn(planted("parent.removeViewAt(index)", "")))
    }

    private companion object {
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val SPACES = Regex("""\s+""")
        val READS_PLACE = Regex("""val (\w+) = parent\.indexOfChild\(slot\)""")
        val PUTS_IN = Regex("""parent\.addView\(picture, (\w+), params\)""")
    }
}
