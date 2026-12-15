package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.gate.MAIN_SOURCES
import dev.breaker.dictation.ui.gate.withoutComments
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The text of the training screens, and of the entry that opens them, read as code. No number other
 * than zero and one, no size in dp, sp or px, no framework import, no colour, typeface, text view,
 * button or hex literal, and no slot or space that the training sources name without the settings
 * screen or the home screen naming it. Each rule has a sample it must refuse and a sample it must
 * accept; the rule tests read the real sources. The slot and space check reads the settings screen
 * and the home screen as its baseline.
 */
class TrainingScreensSourceGateTest {

    private val trainingFolder = "screen/training/"
    private val outsideFiles = setOf("screen/ConfirmBlock.kt", "screen/settings/SettingsTrainRows.kt", "TrainingEntry.kt")
    private val entryFile = "TrainingEntry.kt"
    private val hostFile = "screen/training/TrainingHostView.kt"

    private val requiredNames = listOf(
        "screen/training/TrainingRecordScreen.kt",
        "screen/training/TrainingTrainScreen.kt",
        "screen/training/TrainingHostView.kt",
        "screen/training/TrainingState.kt",
        "screen/training/TrainingTexts.kt",
        "screen/training/TrainingNodeIds.kt",
        "screen/training/TrainingBlocks.kt",
        "screen/training/TrainingIntentRules.kt",
        "screen/settings/SettingsTrainRows.kt",
        "screen/ConfirmBlock.kt",
        "TrainingEntry.kt",
    )

    private val number = Regex("""(?<![A-Za-z0-9_])\d[\d_]*(?:\.\d+)?[A-Za-z]*""")
    private val sized = Regex("""(?<![A-Za-z0-9_])\d+(?:\.\d+)?(?:dp|sp|px)\b""")
    private val namedForbidden = listOf(
        Regex("""\bColor\b"""),
        Regex("""\bTypeface\b"""),
        Regex("""\bTextView\b"""),
        Regex("""\bButton\("""),
        Regex("""0[xX][0-9A-Fa-f]+"""),
    )
    private val hexString = Regex("""#[0-9A-Fa-f]{6}\b""")
    private val slotName = Regex("""\bPaletteSlot\.([A-Z_]+)\b""")
    private val spaceName = Regex("""\bSpace\.([A-Z]+)\b""")

    /** The training sources read whole: the training folder, and the three files outside it that the screens use. */
    private fun trainingSources(): List<Pair<String, String>> {
        val inFolder = MAIN_SOURCES.filter { (path, _) -> path.startsWith(trainingFolder) }
        val outside = MAIN_SOURCES.filter { (path, _) -> path in outsideFiles }
        return inFolder + outside
    }

    /** The slot names and the space names the settings screen and the home screen name, read from their code. */
    private val settingsAndHomeNames: Pair<Set<String>, Set<String>> by lazy {
        val code = listOf("screen/settings/SettingsBlocks.kt", "screen/settings/SettingsScreen.kt", "screen/home/HomeScreen.kt")
            .joinToString("\n") { name -> withoutCommentsAndStrings(MAIN_SOURCES.first { it.first == name }.second) }
        slotNamesIn(code) to spaceNamesIn(code)
    }

    private fun slotNamesIn(code: String): Set<String> = slotName.findAll(code).map { it.groupValues[1] }.toSet()

    private fun spaceNamesIn(code: String): Set<String> = spaceName.findAll(code).map { it.groupValues[1] }.toSet()

    /** Each number of the code that is not zero or one, line by line; the entry file is left out of this rule only. */
    private fun integerProblems(path: String, text: String): List<String> {
        if (path == entryFile) return emptyList()
        return withoutCommentsAndStrings(text).lines().flatMapIndexed { index, line ->
            number.findAll(line).map { it.value }
                .filter { it != "0" && it != "1" }
                .map { "$path:${index + 1}: integer literal $it" }
                .toList()
        }
    }

    /** Each number of the code with a size suffix. */
    private fun sizedProblems(path: String, text: String): List<String> =
        withoutCommentsAndStrings(text).lines().flatMapIndexed { index, line ->
            sized.findAll(line).map { "$path:${index + 1}: sized number ${it.value}" }.toList()
        }

    /** Each import of the framework outside the host view and the entry file. */
    private fun importProblems(path: String, text: String): List<String> {
        if (path == hostFile || path == entryFile) return emptyList()
        return withoutCommentsAndStrings(text).lines()
            .filter { it.trimStart().startsWith("import android.") }
            .map { "$path: framework import ${it.trim()}" }
    }

    /** Each colour, typeface, text view, button or hex literal in the code, and each hex colour string. */
    private fun forbiddenProblems(path: String, text: String): List<String> {
        val code = withoutCommentsAndStrings(text)
        val named = namedForbidden.flatMap { rule -> rule.findAll(code).map { "$path: ${it.value}" }.toList() }
        val hex = hexString.findAll(withoutComments(text)).map { "$path: hex string ${it.value}" }.toList()
        return named + hex
    }

    /** Each slot or space the code names that the settings screen and the home screen do not name. */
    private fun nameProblems(path: String, text: String): List<String> {
        val code = withoutCommentsAndStrings(text)
        val (slots, spaces) = settingsAndHomeNames
        return (slotNamesIn(code) - slots).map { "$path names PaletteSlot.$it, which settings and home do not name" } +
            (spaceNamesIn(code) - spaces).map { "$path names Space.$it, which settings and home do not name" }
    }

    private fun allProblems(path: String, text: String): List<String> =
        integerProblems(path, text) + sizedProblems(path, text) + importProblems(path, text) +
            forbiddenProblems(path, text) + nameProblems(path, text)

    @Test
    fun `the training source set is read whole, with every file the screens are built from`() {
        val sources = trainingSources()
        val paths = sources.map { it.first }
        assertTrue("the training source set holds fewer than ten files: $paths", sources.size >= 10)
        for (name in requiredNames) {
            assertTrue("$name is not in the source set: $paths", name in paths)
        }
    }

    @Test
    fun `no integer literal other than zero and one in the training sources`() {
        val found = trainingSources().flatMap { (path, text) -> integerProblems(path, text) }
        assertEquals("integer literals in the training sources: $found", emptyList<String>(), found)
    }

    @Test
    fun `no dp, sp or px suffixed number in the training sources`() {
        val found = trainingSources().flatMap { (path, text) -> sizedProblems(path, text) }
        assertEquals("sized numbers in the training sources: $found", emptyList<String>(), found)
    }

    @Test
    fun `no android import outside the host view and the entry file`() {
        val found = trainingSources().flatMap { (path, text) -> importProblems(path, text) }
        assertEquals("framework imports in the training sources: $found", emptyList<String>(), found)
    }

    @Test
    fun `no colour, hex literal, typeface, text view or button in the training sources`() {
        val found = trainingSources().flatMap { (path, text) -> forbiddenProblems(path, text) }
        assertEquals("colours, typefaces, text views or buttons in the training sources: $found", emptyList<String>(), found)
    }

    @Test
    fun `every slot and space the training sources name is named by the settings or the home screen`() {
        val (slots, spaces) = settingsAndHomeNames
        assertTrue("settings and home name no slot", slots.isNotEmpty())
        assertTrue("settings and home name no space", spaces.isNotEmpty())
        val found = trainingSources().flatMap { (path, text) -> nameProblems(path, text) }
        assertEquals("names the training sources use and settings and home do not: $found", emptyList<String>(), found)
    }

    @Test
    fun `a label that holds a number is refused`() {
        val sample = """
            package dev.breaker.dictation.ui.screen.training

            internal fun sizedLabel(): Label = Label(id = "sized", text = "Size", role = TypeRole.BODY, color = PaletteSlot.TEXT, size = 14)
        """.trimIndent()
        val problems = integerProblems("screen/training/SizedSample.kt", sample)
        assertTrue("the number 14 was not refused: $problems", problems.any { it.endsWith("integer literal 14") })
    }

    @Test
    fun `an android graphics import is refused`() {
        val sample = "package dev.breaker.dictation.ui.screen.training\n\nimport android.graphics.Color\n"
        val path = "screen/training/ColourSample.kt"
        val framework = importProblems(path, sample)
        assertTrue("the framework import was not refused: $framework", framework.any { it.contains("android.graphics.Color") })
        val colour = forbiddenProblems(path, sample)
        assertTrue("the colour name was not refused: $colour", colour.any { it.endsWith("Color") })
    }

    @Test
    fun `a hex colour string and a dp size are refused`() {
        val hex = forbiddenProblems("screen/training/HexSample.kt", "val shade = \"#1E7A46\"\n")
        assertTrue("the hex string was not refused: $hex", hex.any { it.contains("#1E7A46") })
        val size = sizedProblems("screen/training/SizeSample.kt", "val gap = 8dp\n")
        assertTrue("the dp size was not refused: $size", size.any { it.endsWith("8dp") })
    }

    @Test
    fun `a block built like the theme block is accepted`() {
        val quiet = """
            package dev.breaker.dictation.ui.screen.training

            internal fun quietBlock(id: String, children: List<Node>): Box = Box(
                id = id,
                background = PaletteSlot.BACKGROUND,
                gap = Space.S,
                children = children,
            )
        """.trimIndent()
        assertEquals(emptyList<String>(), allProblems("screen/training/QuietSample.kt", quiet))
    }

    @Test
    fun `the entry file alone may hold numbers, and the same number elsewhere is refused`() {
        val constant = "internal const val COUNT = 2\n"
        assertEquals(emptyList<String>(), integerProblems(entryFile, constant))
        assertTrue(integerProblems("screen/training/TrainingBlocks.kt", constant).isNotEmpty())
    }
}
