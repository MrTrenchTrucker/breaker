package dev.breaker.dictation.ui.render

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The pictures of the How it works page, pinned as text, because putting them on the screen needs the platform.
 * Each rule is shown to fire on an edited copy.
 */
class InfoPicturesRulesTest {

    private val host: String by lazy { sourceOf("screen/howitworks/HowItWorksHostView.kt") }
    private val pictures: String by lazy { sourceOf("render/InfoPictures.kt") }

    private fun sourceOf(relative: String): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/$relative")
        assertTrue("info pictures rules: no source at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    private fun problemsIn(hostText: String, picturesText: String): List<String> = listOfNotNull(
        "the host does not put the pictures into the drawn page".takeUnless {
            hostText.contains("placePictures(rendered, screen.sections, ")
        },
        "a picture does not say what it shows".takeUnless {
            picturesText.contains("picture.contentDescription = section.alt\n")
        },
    )

    private fun replaceOnce(text: String, part: String, other: String): String {
        assertEquals("info pictures rules: not exactly once: $part", 1, text.split(part).size - 1)
        return text.replace(part, other)
    }

    @Test
    fun `the real files meet every rule`() {
        assertEquals(emptyList<String>(), problemsIn(host, pictures))
    }

    @Test
    fun `a host that leaves the slots empty is reported`() {
        val edited = replaceOnce(host, "placePictures(rendered, ", "keep(rendered, ")
        assertEquals(listOf("the host does not put the pictures into the drawn page"), problemsIn(edited, pictures))
    }

    @Test
    fun `a picture without its sentence is reported`() {
        val edited = replaceOnce(pictures, "picture.contentDescription = section.alt\n", "")
        assertEquals(listOf("a picture does not say what it shows"), problemsIn(host, edited))
    }
}
