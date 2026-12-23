package dev.breaker.dictation.ui.screen

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.screen.home.HomeActions
import dev.breaker.dictation.ui.screen.home.HomeNodeIds
import dev.breaker.dictation.ui.screen.home.HomeScreen
import dev.breaker.dictation.ui.screen.home.HomeState
import dev.breaker.dictation.ui.screen.home.HomeTexts
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared confirmation block: its shape and the looks of its buttons, its place in the Home
 * tree, and that no screen that asks before it removes something builds one inline.
 */
class ConfirmBlockTest {

    /** The screens that ask before they remove something, relative to the ui package. */
    private val confirmingScreens = listOf(
        "screen/home/HomeScreen.kt",
        "screen/training/TrainingTrainScreen.kt",
    )

    private val boxCall = Regex("""\bBox\(""")

    /** Each `Box(` call in [code] with its argument text, from the opening parenthesis to its match. */
    private fun boxCalls(code: String): List<String> = boxCall.findAll(code).map { match ->
        val open = match.range.last
        var depth = 0
        var i = open
        while (i < code.length) {
            val c = code[i]
            if (c == '(') depth++ else if (c == ')') {
                depth--
                if (depth == 0) break
            }
            i++
        }
        code.substring(open, minOf(i + 1, code.length))
    }.toList()

    /** The Box calls in [text] that build a confirmation block, named by a `CONFIRM_` id. */
    private fun inlineConfirmBlocks(text: String): List<String> =
        boxCalls(withoutCommentsAndStrings(text)).filter { it.contains("CONFIRM_") }

    @Test
    fun theSharedBlockHasARaisedConfirmOverAnOutlinedCancel() {
        val built = confirmBlock(
            blockId = "b.block", questionId = "b.q", question = HomeTexts.SIGN_OUT_ASK,
            noteId = "b.n", note = HomeTexts.SIGN_OUT_NOTE,
            confirmId = "b.yes", confirmText = HomeTexts.SIGN_OUT, confirmIntent = ScreenIntent.Home(HomeActions.SIGN_OUT_CONFIRM),
            cancelId = "b.no", cancelText = HomeTexts.CANCEL, cancelIntent = ScreenIntent.Home(HomeActions.CANCEL),
        )
        val expected = Box(
            "b.block", PaletteSlot.SURFACE, pad = Space.L, gap = Space.S,
            children = listOf(
                Label("b.q", HomeTexts.SIGN_OUT_ASK, TypeRole.BODY, PaletteSlot.TEXT),
                Label("b.n", HomeTexts.SIGN_OUT_NOTE, TypeRole.BODY, PaletteSlot.TEXT_MUTED),
                Action("b.yes", HomeTexts.SIGN_OUT, intent = ScreenIntent.Home(HomeActions.SIGN_OUT_CONFIRM), kit = KitLook.RAISED),
                Action("b.no", HomeTexts.CANCEL, intent = ScreenIntent.Home(HomeActions.CANCEL), kit = KitLook.OUTLINED),
            ),
        )
        assertEquals(expected, built)
    }

    @Test
    fun theConfirmLookPaintsTheConfirmButtonAndNeverTheCancelButton() {
        for (look in listOf(KitLook.RAISED, KitLook.DANGER)) {
            val built = confirmBlock(
                blockId = "b.block", questionId = "b.q", question = HomeTexts.SIGN_OUT_ASK,
                noteId = "b.n", note = HomeTexts.SIGN_OUT_NOTE,
                confirmId = "b.yes", confirmText = HomeTexts.SIGN_OUT, confirmIntent = ScreenIntent.Home(HomeActions.SIGN_OUT_CONFIRM),
                cancelId = "b.no", cancelText = HomeTexts.CANCEL, cancelIntent = ScreenIntent.Home(HomeActions.CANCEL),
                confirmLook = look,
            )
            assertEquals(
                "the looks of the two buttons for $look",
                listOf("b.yes" to look, "b.no" to KitLook.OUTLINED),
                built.children.filterIsInstance<Action>().map { it.id to it.kit },
            )
        }
    }

    @Test
    fun theHomeConfirmationIsTheSharedBlockBeforeTheBottomStripes() {
        // The block written out with the Home ids, words and intents.
        val block = Box(
            HomeNodeIds.CONFIRM_BLOCK, PaletteSlot.SURFACE, pad = Space.L, gap = Space.S,
            children = listOf(
                Label(HomeNodeIds.CONFIRM_QUESTION, HomeTexts.SIGN_OUT_ASK, TypeRole.BODY, PaletteSlot.TEXT),
                Label(HomeNodeIds.CONFIRM_NOTE, HomeTexts.SIGN_OUT_NOTE, TypeRole.BODY, PaletteSlot.TEXT_MUTED),
                Action(HomeNodeIds.CONFIRM_SIGN_OUT, HomeTexts.SIGN_OUT, intent = ScreenIntent.Home(HomeActions.SIGN_OUT_CONFIRM), kit = KitLook.RAISED),
                Action(HomeNodeIds.CONFIRM_CANCEL, HomeTexts.CANCEL, intent = ScreenIntent.Home(HomeActions.CANCEL), kit = KitLook.OUTLINED),
            ),
        )
        val home = HomeScreen()
        val closed = home.render(HomeState(confirmSignOut = false)).nodes
        val open = home.render(HomeState(confirmSignOut = true)).nodes
        val stripes = closed.indexOfFirst { it is BottomStripes }
        assertTrue("the Home screen has no bottom stripes to place the block before", stripes > 0)
        // The block stands after the last line and before the bottom stripes.
        val expected: List<Node> = closed.subList(0, stripes) + block + closed.subList(stripes, closed.size)
        assertEquals(expected, open)
        assertEquals(1, open.count { it.id == HomeNodeIds.CONFIRM_BLOCK })
    }

    @Test
    fun theTwoConfirmingScreensCallTheSharedBlockAndBuildNoneInline() {
        for (path in confirmingScreens) {
            val text = mainSourceOf(path)
            assertTrue("$path does not call confirmBlock(", withoutCommentsAndStrings(text).contains("confirmBlock("))
            assertEquals("$path builds a confirmation block inline", emptyList<String>(), inlineConfirmBlocks(text))
        }
        for (path in confirmingScreens.filter { it.contains("training") }) {
            val boxes = boxCalls(withoutCommentsAndStrings(mainSourceOf(path)))
            assertEquals(
                "$path builds a surface box with the confirmation padding itself",
                emptyList<String>(),
                boxes.filter { it.contains("PaletteSlot.SURFACE") && it.contains("Space.L") },
            )
        }
    }

    @Test
    fun theCheckRefusesAnInlineCopyAndAcceptsTheSharedCallAndACard() {
        val inline = "fun build(): Box = Box(HomeNodeIds.CONFIRM_BLOCK, PaletteSlot.SURFACE, pad = Space.L, gap = Space.S, children = listOf())"
        assertEquals(1, inlineConfirmBlocks(inline).size)
        val shared = "add(confirmBlock(HomeNodeIds.CONFIRM_BLOCK, HomeNodeIds.CONFIRM_QUESTION, HomeTexts.SIGN_OUT_ASK))"
        assertEquals(emptyList<String>(), inlineConfirmBlocks(shared))
        val card = "Box(id = HomeNodeIds.CARD, background = PaletteSlot.SURFACE, edge = PaletteSlot.ACCENT, pad = Space.L, gap = Space.S)"
        assertEquals(emptyList<String>(), inlineConfirmBlocks(card))
    }
}
