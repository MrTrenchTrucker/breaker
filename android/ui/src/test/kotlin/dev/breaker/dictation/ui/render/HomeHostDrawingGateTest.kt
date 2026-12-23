package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The Home view draws through HomeDrawing only. HomeDrawingTest shows what the page holds after a tap and
 * after a redraw; that is worth something only while the view takes every page from the same class. No JVM
 * test can build the view, so the rules read its source with comments and literal text removed. Each rule
 * holds on the real file and fires on an edited copy, and an edit fails by name when its text is not
 * there exactly once.
 */

private const val HOST_FILE = "render/HomeHostView.kt"
private const val DRAWING_FILE = "screen/home/HomeDrawing.kt"

private const val PAST = "the view reaches the intent handler past the drawing"
private const val OTHER_PAGE = "draw does not display the page the drawing answers"
private const val SECOND_PAGE = "a page is displayed outside draw"
private const val OTHER_FACTS = "a drawing is not made from the facts of the app"
private const val OUT_OF_SIGHT = "the question a tap opened is not brought into view after the next layout"
private const val OWN_PART = "the view sets a part of the page the taps own"

/** A name of the Android framework or of the support libraries, written out in code. */
private val PLATFORM_NAME = Regex("""(?<![\w.])androidx?(?:\s*\.\s*\w+)+""")

/** The last step of a displayed page: the question is brought into view only for the page it opened on. */
private const val REVEAL_ON_OPENING = "menuBack(split.first.isNotEmpty())if(handler.questionOpened)revealQuestion()}"

/** The step itself: it waits for one layout, looks the question up then and asks for the whole block. */
private const val REVEAL_AFTER_LAYOUT = "privatefunrevealQuestion(){viewTreeObserver.addOnGlobalLayoutListener(" +
    "object:ViewTreeObserver.OnGlobalLayoutListener{overridefunonGlobalLayout(){viewTreeObserver.removeOnGlobalLayoutListener(this)" +
    "valquestion=findTagged(this@HomeHostView,HomeNodeIds.CONFIRM_BLOCK)?:return" +
    "question.requestRectangleOnScreen(Rect(0,0,question.width,question.height),true)}})}"

private val OWN_PARTS = Regex("""\b(?:menuOpen|opened|confirmSignOut)\s*=(?!=)""")

private fun count(pattern: String, code: String): Int = Regex(pattern).findAll(code).count()

/** The named problems with the drawing in [text]; an empty list means the view draws through HomeDrawing only. */
private fun drawingProblemsIn(text: String): List<String> {
    val code = withoutCommentsAndStrings(text)
    val flat = code.replace(Regex("""\s+"""), "")
    val problems = mutableListOf<String>()
    // The handler is named by its import and by the parameter, and the parameter is read once, by the drawing.
    val handedOver = flat.contains(",intents:HomeIntentHandler,") && flat.contains("privatevalhandler=HomeDrawing(intents)")
    if (!handedOver || count("""\bintents\b""", code) != 2 || count("""\bHomeIntentHandler\b""", code) != 2) problems += PAST
    if (!flat.contains("privatefundraw(state:HomeState){valscreen=handler.show(state.copy(notice=shownNotice))drawn=screenshow(screen)}")) {
        problems += OTHER_PAGE
    }
    // The declaration, the call on the drawing and the one display of its answer.
    if (count("""\bshow\s*\(""", code) != 3) problems += SECOND_PAGE
    if (count("""(?<!fun )\bdraw\s*\((?!\s*merged\s*\()""", code) != 0) problems += OTHER_FACTS
    if (OWN_PARTS.containsMatchIn(code)) problems += OWN_PART
    if (!flat.contains(REVEAL_ON_OPENING) || !flat.contains(REVEAL_AFTER_LAYOUT) || count("""\brevealQuestion\b""", code) != 2) {
        problems += OUT_OF_SIGHT
    }
    return problems
}

/** [text] with [part] replaced by [other]; fails by name when [part] is not exactly once in [text]. */
private fun replaceOnce(text: String, part: String, other: String): String {
    assertEquals("ui: home drawing: the text to change must be in the source exactly once: $part", 1, Regex(Regex.escape(part)).findAll(text).count())
    return text.replace(part, other)
}

/** The Home view's one way to a page, pinned as text. */
class HomeHostDrawingGateTest {
    private val host = mainSourceOf(HOST_FILE)

    private val refresh = "    override fun refresh() {\n"

    private fun assertFires(what: String, edited: String, problem: String) {
        val problems = drawingProblemsIn(edited)
        assertTrue("ui: home drawing: $what must be reported with '$problem', got $problems", problem in problems)
    }

    @Test
    fun `the real view draws through the shared drawing only`() {
        assertEquals("ui: home drawing: the real view", emptyList<String>(), drawingProblemsIn(host))
    }

    @Test
    fun `a view that goes past the shared drawing is reported`() {
        val kept = replaceOnce(host, "    intents: HomeIntentHandler,\n", "    private val intents: HomeIntentHandler,\n")
        val past = replaceOnce(kept, "handler.show(state.copy(notice = shownNotice))", "intents.show(state.copy(notice = shownNotice))")
        assertFires("a page from the handler itself", past, PAST)
        assertFires("a page from the handler itself", past, OTHER_PAGE)
        assertFires("the handler in place of the drawing", replaceOnce(host, "HomeDrawing(intents)", "intents"), PAST)
        assertFires("a handler of its own", replaceOnce(host, "HomeDrawing(intents)", "HomeDrawing(HomeIntentHandler(page()))"), PAST)
    }

    @Test
    fun `a page displayed or drawn another way is reported`() {
        val second = replaceOnce(host, refresh, refresh + "        show(handler.handle(ScreenIntent.Home(HomeActions.CANCEL)))\n")
        assertFires("a page displayed outside draw", second, SECOND_PAGE)
        assertFires("a drawing of an empty state", replaceOnce(host, refresh, refresh + "        draw(HomeState())\n"), OTHER_FACTS)
    }

    @Test
    fun `a view that sets a part the taps own is reported`() {
        val notice = "        notice = handler.notice(),\n"
        for (part in listOf("menuOpen", "opened", "confirmSignOut")) {
            assertFires("$part set by the view", replaceOnce(host, notice, "$notice        $part = false,\n"), OWN_PART)
        }
    }

    @Test
    fun `a question that is not brought into view when it opens is reported`() {
        val step = "        if (handler.questionOpened) revealQuestion()\n"
        assertFires("a question left out of sight", replaceOnce(host, step, ""), OUT_OF_SIGHT)
        assertFires("a page moved at every redraw", replaceOnce(host, step, "        revealQuestion()\n"), OUT_OF_SIGHT)
        assertFires("a listener that stays", replaceOnce(host, "                viewTreeObserver.removeOnGlobalLayoutListener(this)\n", ""), OUT_OF_SIGHT)
        assertFires("another part of the page", replaceOnce(host, "findTagged(this@HomeHostView, HomeNodeIds.CONFIRM_BLOCK)", "findTagged(this@HomeHostView, HomeNodeIds.CARD)"), OUT_OF_SIGHT)
    }

    @Test
    fun `a comment that names another way is not a change`() {
        val commented = replaceOnce(host, refresh, "$refresh        // show(intents.show(HomeState(menuOpen = false)))\n")
        assertEquals("ui: home drawing: a comment", emptyList<String>(), drawingProblemsIn(commented))
    }

    @Test
    fun `the shared drawing names no platform type`() {
        val drawing = withoutCommentsAndStrings(mainSourceOf(DRAWING_FILE))
        assertEquals("ui: home drawing: platform names", emptyList<String>(), PLATFORM_NAME.findAll(drawing).map { it.value }.toList())
        assertTrue("ui: home drawing: an import is seen", PLATFORM_NAME.containsMatchIn("import android.view.View\n$drawing"))
    }
}
