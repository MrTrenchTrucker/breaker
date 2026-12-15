package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/*
 * The structural dump: the format of the text and JSON a tree is written as, the dump of every
 * named state of the training screens and of Settings, and the check that the training screens
 * add no look to the existing screens. The files go to build/reports/training-structure under the
 * module directory.
 *
 * The VS settings line of each dump is checked against the looks of all four existing screens:
 * Settings, Home, History and About. The slot and space check against Settings and Home is in the
 * vocabulary pin test.
 */
class TrainingStructureDumpTest {

    /** A small tree with one of each look the dump prints: a box, a label, a button and a spacer. */
    private fun fixedTree(color: PaletteSlot = PaletteSlot.TEXT): Screen = Screen(
        id = "fixed",
        title = "Fixed",
        nodes = listOf(
            Box(
                id = "fixed.box",
                background = PaletteSlot.BACKGROUND,
                gap = Space.S,
                children = listOf(
                    Label(id = "fixed.label", text = "Hello", role = TypeRole.BODY, color = color),
                    Action(
                        id = "fixed.action",
                        text = "Go",
                        emphasis = Emphasis.PRIMARY,
                        intent = ScreenIntent.Setup("go"),
                        kit = KitLook.RAISED,
                    ),
                ),
            ),
            Spacer(id = "fixed.gap", size = Space.L),
        ),
    )

    private val expectedNodeLines = listOf(
        "SCREEN fixed  title=\"Fixed\"",
        "  Box  fixed.box  background=BACKGROUND  outline=none  edge=none  pad=NONE  gap=S  horizontal=false  spread=false  intent=none",
        "    Label  fixed.label  text=\"Hello\"  role=BODY  color=TEXT  align=START  caps=false  italic=false",
        "    Action  fixed.action  text=\"Go\"  kit=RAISED  emphasis=PRIMARY  enabled=true  compact=false  intent=Setup(action=go, id=)  description=none",
        "  Spacer  fixed.gap  size=L",
    )

    private val expectedSummary = "SUMMARY  slots={BACKGROUND, TEXT}  roles={BODY}  spaces={L, NONE, S}  kits={RAISED}  " +
        "emphases={PRIMARY}  aligns={START}  flags={}  kinds={Action, Box, Label, Spacer}"

    /** The directory the dump files go to: the module directory's build reports. */
    private fun dumpDirectory(): File = File(System.getProperty("user.dir"), "build/reports/training-structure")

    /** Writes the text dump and the JSON of [screen] as [stem].txt and [stem].json; a failed write fails the test. */
    private fun writeDump(dir: File, stem: String, screen: Screen, baseline: ScreenVocabulary): List<File> {
        val text = File(dir, "$stem.txt")
        val json = File(dir, "$stem.json")
        text.writeText(dumpText(screen, baseline))
        json.writeText(jsonOf(screen))
        assertTrue("the text dump of $stem is empty", text.length() > 0)
        assertTrue("the json of $stem is empty", json.length() > 0)
        return listOf(text, json)
    }

    @Test
    fun `the dump of a fixed small tree is exactly the expected lines`() {
        val tree = fixedTree()
        assertEquals(expectedNodeLines, nodeLines(tree))
        assertEquals(expectedSummary, summaryLine(vocabularyOf(tree)))
    }

    @Test
    fun `two trees that differ in one colour dump differently`() {
        val baseline = existingVocabulary()
        val plain = dumpText(fixedTree(PaletteSlot.TEXT), baseline)
        val muted = dumpText(fixedTree(PaletteSlot.TEXT_MUTED), baseline)
        assertNotEquals("a changed colour did not change the dump", plain, muted)
        assertTrue("the muted tree does not print its colour: $muted", muted.contains("color=TEXT_MUTED"))
    }

    @Test
    fun `every training state adds no look that the existing screens do not use`() {
        val baseline = existingVocabulary()
        val screens = allTrainingScreens()
        assertTrue("no training state was rendered", screens.isNotEmpty())
        val found = screens.mapIndexedNotNull { index, screen ->
            vocabularyOf(screen).newTokens(baseline).filterValues { it.isNotEmpty() }
                .takeIf { it.isNotEmpty() }?.let { "training screen $index: $it" }
        }
        assertEquals("looks added by the training screens: $found", emptyList<String>(), found)
    }

    @Test
    fun `the dump files are written for every named state, and the printed dumps reach the output`() {
        val dir = dumpDirectory()
        assertTrue("the dump folder could not be made: ${dir.absolutePath}", dir.mkdirs() || dir.isDirectory)
        assertTrue("the dump folder is missing: ${dir.absolutePath}", dir.isDirectory)
        val baseline = existingVocabulary()
        val written = mutableListOf<File>()
        for ((name, state) in namedRecordStates()) {
            written += writeDump(dir, "training.record.$name", TrainingRecordScreen().render(state), baseline)
        }
        for ((name, state) in namedTrainStates()) {
            written += writeDump(dir, "training.train.$name", TrainingTrainScreen().render(state), baseline)
        }
        for ((name, screen) in namedSettingsStates()) {
            written += writeDump(dir, "settings.$name", screen, baseline)
        }
        assertEquals("dump files written", 26, written.size)
        assertTrue("a dump file is missing: $written", written.all { it.isFile && it.length() > 0 })
        val settingsDump = dumpText(namedSettingsStates().getValue("voice-on-row-hidden"), baseline)
        val trainingDump = dumpText(namedTrainStates().getValue("idle-enough").let { TrainingTrainScreen().render(it) }, baseline)
        println(settingsDump)
        println(trainingDump)
        assertTrue("the Settings dump has no title line", settingsDump.startsWith("SCREEN settings  title=\"Settings\""))
        assertTrue("the training dump has no title line", trainingDump.startsWith("SCREEN training.train  title="))
    }

    @Test
    fun `the json of the fixed tree has one object per node, each with its kind`() {
        val json = jsonOf(fixedTree())
        assertTrue("the json does not open on the box: $json", json.startsWith("[{\"depth\":0,\"kind\":\"Box\",\"id\":\"fixed.box\""))
        assertEquals("one kind per node in $json", 4, json.split("\"kind\":").size - 1)
    }
}
