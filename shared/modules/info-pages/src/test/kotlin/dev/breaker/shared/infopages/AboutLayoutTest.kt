package dev.breaker.shared.infopages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The About layout of the app, held to the golden file that also holds the website's layout. */
class AboutLayoutTest {

    private val golden: Map<*, *> = GoldenJson(GoldenFiles.read("about-layout.json")).read() as Map<*, *>

    /** The entries of an object with their order, which two equal maps do not compare. */
    private fun inOrder(value: Any?): List<Pair<Any?, Any?>> = (value as Map<*, *>).entries.map { it.key to it.value }

    private fun listAt(key: String): List<List<Pair<Any?, Any?>>> = (golden[key] as List<*>).map { inOrder(it) }

    @Test
    fun `the golden file holds the eight values of the layout and nothing else`() {
        assertEquals(
            setOf("parts", "buttons", "setupRows", "words", "licenses", "repoUrl", "issuesUrl", "introLink"),
            golden.keys,
        )
    }

    @Test
    fun `the parts are the golden parts in order`() {
        assertEquals(6, AboutLayout.PARTS.size)
        assertEquals(
            listAt("parts"),
            AboutLayout.PARTS.map { listOf("id" to it.name.lowercase(), "sectionId" to it.sectionId) },
        )
    }

    @Test
    fun `the buttons are the golden buttons in order`() {
        assertEquals(4, AboutLayout.BUTTONS.size)
        assertEquals(
            listAt("buttons"),
            AboutLayout.BUTTONS.map { listOf("id" to it.id, "label" to it.label, "url" to it.url) },
        )
    }

    @Test
    fun `the setup rows are the golden rows in order`() {
        assertEquals(5, SetupRow.entries.size)
        assertEquals(
            listAt("setupRows"),
            SetupRow.entries.map { row -> listOf("id" to row.id, "platforms" to row.platforms.map { it.name.lowercase() }) },
        )
    }

    @Test
    fun `the ten words are the golden words in order`() {
        assertEquals(
            inOrder(golden["words"]),
            listOf(
                "setupTitle" to AboutLayout.SETUP_TITLE,
                "appVersionLabel" to AboutLayout.APP_VERSION_LABEL,
                "serverVersionLabel" to AboutLayout.SERVER_VERSION_LABEL,
                "serverAddressLabel" to AboutLayout.SERVER_ADDRESS_LABEL,
                "connected" to AboutLayout.CONNECTED,
                "notConnected" to AboutLayout.NOT_CONNECTED,
                "checkingConnection" to AboutLayout.CHECKING_CONNECTION,
                "checkForUpdates" to AboutLayout.CHECK_FOR_UPDATES,
                "installUpdate" to AboutLayout.INSTALL_UPDATE,
                "licenseUnreadable" to AboutLayout.LICENSE_UNREADABLE,
            ),
        )
    }

    @Test
    fun `the licenses are the golden licenses in order`() {
        assertEquals(11, AboutLayout.LICENSES.size)
        assertEquals(listAt("licenses"), AboutLayout.LICENSES.map { listOf("title" to it.title, "file" to it.file) })
    }

    @Test
    fun `the addresses and the link of the first sentence are the golden ones`() {
        assertEquals(golden["repoUrl"], AboutLayout.REPO_URL)
        assertEquals(golden["issuesUrl"], AboutLayout.ISSUES_URL)
        assertEquals(
            inOrder(golden["introLink"]),
            listOf("word" to AboutLayout.INTRO_LINK.word, "url" to AboutLayout.INTRO_LINK.url),
        )
    }

    @Test
    fun `the app has all five setup rows and the website three`() {
        assertEquals(
            listOf(
                SetupRow.APP_VERSION, SetupRow.SERVER_VERSION, SetupRow.SERVER_ADDRESS,
                SetupRow.CHECK_FOR_UPDATES, SetupRow.INSTALL_UPDATE,
            ),
            AboutLayout.setupRows(InfoPlatform.APP),
        )
        assertEquals(
            listOf(SetupRow.SERVER_VERSION, SetupRow.SERVER_ADDRESS, SetupRow.CHECK_FOR_UPDATES),
            AboutLayout.setupRows(InfoPlatform.WEB),
        )
    }

    @Test
    fun `a part draws its own section of the real source and the setup box and the buttons draw none`() {
        for (platform in InfoPlatform.entries) {
            val sections = InfoPages.sections(InfoPage.ABOUT, platform)
            assertEquals("$platform", "credits", AboutLayout.section(AboutPart.CREDITS, sections)?.id)
            assertNull("$platform", AboutLayout.section(AboutPart.SETUP, sections))
            assertNull("$platform", AboutLayout.section(AboutPart.BUTTONS, sections))
        }
    }

    @Test
    fun `a section that is missing is null and of two with one id the first counts`() {
        fun section(id: String, text: String) = InfoSection(id, null, listOf(text), null, null)
        val other = section("what", "Another.")
        val first = section("credits", "First.")
        val second = section("credits", "Second.")
        assertNull(AboutLayout.section(AboutPart.CREDITS, emptyList()))
        assertNull(AboutLayout.section(AboutPart.CREDITS, listOf(other)))
        assertEquals(first, AboutLayout.section(AboutPart.CREDITS, listOf(other, first, second)))
    }

    @Test
    fun `the link begins at the name in the real first sentence`() {
        val before = "Breaker is a self-hosted voice-to-text transcription service built by "
        for (platform in InfoPlatform.entries) {
            val sentence = AboutLayout.section(AboutPart.INTRO, InfoPages.sections(InfoPage.ABOUT, platform))!!.paragraphs.single()
            assertEquals("$platform", before.length, AboutLayout.linkStart(sentence))
        }
    }

    @Test
    fun `a text without the name has no link and the case counts`() {
        assertEquals(-1, AboutLayout.linkStart(""))
        assertEquals(-1, AboutLayout.linkStart("mrtrenchtrucker"))
        assertEquals("the first of two", 0, AboutLayout.linkStart("MrTrenchTrucker and MrTrenchTrucker"))
    }

    /**
     * Reads the JSON the golden file is written in: objects, lists, plain strings and null. Anything else, an escape
     * in a string too, stops the test with the place in the text.
     */
    private class GoldenJson(private val text: String) {
        private var at = 0

        fun read(): Any? {
            val value = value()
            space()
            check(at == text.length) { "about-layout.json: text after the end at $at" }
            return value
        }

        private fun value(): Any? {
            space()
            return when (text.getOrNull(at)) {
                '{' -> entries('}') { string().also { take(':') } to value() }.also { pairs ->
                    check(pairs.distinctBy { it.first }.size == pairs.size) { "about-layout.json: a name twice before $at" }
                }.toMap()
                '[' -> entries(']') { value() }
                '"' -> string()
                else -> {
                    check(text.startsWith("null", at)) { "about-layout.json: no value at $at" }
                    at += 4
                    null
                }
            }
        }

        /** The entries between the bracket at the current place and [end], with one comma between two of them. */
        private fun <T> entries(end: Char, one: () -> T): List<T> {
            at++
            space()
            val found = mutableListOf<T>()
            if (text.getOrNull(at) != end) {
                do {
                    found.add(one())
                } while (comma())
            }
            take(end)
            return found
        }

        private fun comma(): Boolean {
            space()
            return (text.getOrNull(at) == ',').also { if (it) at++ }
        }

        private fun string(): String {
            take('"')
            val end = text.indexOf('"', at)
            check(end >= 0) { "about-layout.json: a string without an end at $at" }
            val value = text.substring(at, end)
            check('\\' !in value && value.none { it < ' ' }) { "about-layout.json: a string that is not plain at $at" }
            at = end + 1
            return value
        }

        private fun take(wanted: Char) {
            space()
            check(text.getOrNull(at) == wanted) { "about-layout.json: no $wanted at $at" }
            at++
        }

        private fun space() {
            while (text.getOrNull(at)?.let { it in " \n" } == true) at++
        }
    }
}
