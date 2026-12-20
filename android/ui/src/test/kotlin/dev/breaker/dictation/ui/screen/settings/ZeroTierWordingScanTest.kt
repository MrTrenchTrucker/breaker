package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.gate.MAIN_SOURCES
import dev.breaker.dictation.ui.gate.withoutComments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The words the app draws, checked over the Kotlin sources of the ui main tree. A comment is not shown to
 * anyone, so comments are removed before the scan; a string literal is what the screens draw, so string
 * literals stay in the text the scan reads. Every file of that tree is read, and a sample line is run first
 * so that an empty scan cannot pass.
 */
class ZeroTierWordingScanTest {

    private val VPN_NAME = Regex("""(?i)zerotier""")

    /** The lines of [text], comments removed, that name the VPN. */
    private fun namingLines(text: String): List<String> =
        withoutComments(text).lines().filter { VPN_NAME.containsMatchIn(it) }

    @Test
    fun `no string the ui main tree holds names the VPN`() {
        assertTrue("the scan read no sources from the ui main tree", MAIN_SOURCES.isNotEmpty())
        assertEquals(
            "the scan must read the settings texts file",
            1,
            MAIN_SOURCES.count { (path, _) -> path.endsWith("SettingsTexts.kt") },
        )
        assertEquals("a string that names the VPN must be reported", 1, namingLines("const val X = \"over ZeroTier.\"\n").size)
        assertEquals("a comment that names the VPN is not reported", 0, namingLines("// over ZeroTier\n").size)
        val found = MAIN_SOURCES.flatMap { (path, text) -> namingLines(text).map { line -> "$path: $line" } }
        assertEquals("the VPN name in the ui main tree: $found", emptyList<String>(), found)
    }
}
