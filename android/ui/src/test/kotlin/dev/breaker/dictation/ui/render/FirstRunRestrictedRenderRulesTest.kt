package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The restricted-settings help of the first-run permission page, pinned as text, because no JVM
 * test can build the view. The restricted lines are drawn in the body words, the app info button
 * comes after the note and before step three and sends the app info tap, and the other extra lines
 * stay muted. Each rule reads the real file with comments and literals removed and whitespace
 * flattened, and is shown to fire on an edited copy of that file. Each edit is made by a helper
 * that first proves the text it changes is present exactly once, so a sample cannot pass by
 * changing nothing.
 */

private const val PAGE_SOURCE = "render/FirstRunPageViews.kt"

/** The loop that draws the restricted lines, with its opening brace. */
private val RESTRICTED_LOOP = Regex("""for \(line in restricted\) \{""")

/** The header of the app info button function, up to its opening brace. */
private val APP_INFO_BUTTON_HEADER = Regex("""fun appInfoButton\(.*?\{""")

/** The app info draw inside the restricted loop, as it is written in the file. */
private const val APP_INFO_DRAW =
    "if (line == SetupTexts.RESTRICTED_STEP_3 && FirstRunWords.appInfoOffered(shown.page, shown.state)) page.addView(appInfoButton(onTap))"

/** The line that draws the other extra lines muted, as it is written in the file. */
private const val EXTRAS_DRAW =
    "for (extra in FirstRunWords.extras(shown.page, shown.state)) if (extra !in restricted) page.addView(mutedText(extra))"

/** The words of the app info button, as the button is built in the file. */
private const val APP_INFO_WORDS = "FirstRunWords.buttonFor(OpenAction.APP_INFO), theme)"

/** The tap of the app info button, as it is written in the file. */
private const val APP_INFO_TAP = "button.setOnClickListener { onTap(OpenAction.APP_INFO) }"

/** The line that holds the restricted lines to the accessibility page, as it is written in the file. */
private const val RESTRICTED_HELD =
    "val restricted = if (shown.page == FirstRunPage.ACCESSIBILITY) FirstRunWords.restrictedLines(shown.state) else emptyList()"

/** [text] with the code of the file flattened the way the rules read it. */
private fun flatCode(text: String): String = shaped(withoutCommentsAndStrings(text))

/** The text inside the brace at [open], up to the brace that closes it. */
private fun braceBlock(code: String, open: Int): String {
    var depth = 0
    for (index in open until code.length) {
        when (code[index]) {
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return code.substring(open + 1, index)
            }
        }
    }
    return code.substring(open + 1)
}

/** [text] with its one occurrence of [wanted] replaced by [replacement]; fails unless [wanted] is present exactly once. */
private fun editOnce(text: String, wanted: String, replacement: String): String {
    assertEquals("the text to change is not present exactly once: $wanted", 1, text.split(wanted).size - 1)
    return text.replace(wanted, replacement)
}

/** Asserts that one of [problems] names [reason], so the edited sample is shown to fire. */
private fun assertFires(what: String, problems: List<String>, reason: String) {
    assertTrue("$what: nothing fired, expected '$reason' in $problems", problems.any { it.contains(reason) })
}

/** Clause one: the restricted lines are drawn in the body words, and the app info button comes before the step three line. */
private fun restrictedProblemsIn(text: String): List<String> {
    val code = flatCode(text)
    val loop = RESTRICTED_LOOP.find(code) ?: return listOf("the restricted lines are not drawn in one loop")
    val body = braceBlock(code, loop.range.last)
    val problems = mutableListOf<String>()
    if (!code.contains(flatCode(RESTRICTED_HELD))) problems.add("the restricted lines are not held to the accessibility page")
    if (!body.contains("page.addView(bodyText(line))")) problems.add("a restricted line is not drawn in the body words")
    if (body.contains("mutedText")) problems.add("a restricted line is drawn muted")
    if (!body.contains("FirstRunWords.appInfoOffered(shown.page, shown.state)")) problems.add("the app info button is not held to the page and the help")
    val button = body.indexOf("page.addView(appInfoButton(onTap))")
    val line = body.indexOf("page.addView(bodyText(line))")
    if (button < 0) {
        problems.add("the app info button is not drawn in the restricted lines")
    } else if (line >= 0 && button > line) {
        problems.add("the app info button comes after the line it should precede")
    }
    if (!body.contains(flatCode(APP_INFO_DRAW))) problems.add("the app info button is not drawn before step three")
    if (body.split("page.addView(appInfoButton(onTap))").size - 1 != 1) problems.add("the app info button is not drawn once")
    return problems
}

/** Clause two: the other extra lines are drawn muted, and the restricted ones are left to the loop. */
private fun limitsProblemsIn(text: String): List<String> =
    if (flatCode(text).contains(flatCode(EXTRAS_DRAW))) emptyList() else listOf("an extra line is not drawn muted outside the restricted lines")

/** Clause three: the app info button is the neutral button with the app info words, and sends the app info tap. */
private fun buttonProblemsIn(text: String): List<String> {
    val code = flatCode(text)
    val header = APP_INFO_BUTTON_HEADER.find(code) ?: return listOf("the app info button is not built")
    val body = braceBlock(code, header.range.last)
    val problems = mutableListOf<String>()
    if (!body.contains("NeutralButtonView(context, " + flatCode(APP_INFO_WORDS))) problems.add("the app info button does not carry the app info words")
    if (!body.contains(flatCode(APP_INFO_TAP))) problems.add("the app info button does not send the app info tap")
    return problems
}

/** The first-run permission page, pinned as text: each clause on the real file, and edited copies that must fail. */
class FirstRunRestrictedRenderRulesTest {
    private val page: String = mainSourceOf(PAGE_SOURCE)

    @Test
    fun `the restricted lines are drawn in the body words and the app info button comes before step three`() {
        assertEquals("the restricted lines of the real page", emptyList<String>(), restrictedProblemsIn(page))
        assertFires(
            "a restricted line drawn muted",
            restrictedProblemsIn(editOnce(page, "page.addView(bodyText(line))", "page.addView(mutedText(line))")),
            "drawn muted",
        )
        assertFires(
            "no app info button",
            restrictedProblemsIn(editOnce(page, "page.addView(appInfoButton(onTap))", "Unit")),
            "not drawn",
        )
        assertFires(
            "the restricted lines on every permission page",
            restrictedProblemsIn(editOnce(page, RESTRICTED_HELD, "val restricted = FirstRunWords.restrictedLines(shown.state)")),
            "not held to the accessibility page",
        )
        assertFires(
            "the button not held to the page and the help",
            restrictedProblemsIn(editOnce(page, APP_INFO_DRAW, "if (line == SetupTexts.RESTRICTED_STEP_3) page.addView(appInfoButton(onTap))")),
            "not held",
        )
        assertFires(
            "the button with no condition",
            restrictedProblemsIn(editOnce(page, APP_INFO_DRAW, "page.addView(appInfoButton(onTap))")),
            "not drawn before step three",
        )
        assertFires(
            "the button without the step three test",
            restrictedProblemsIn(editOnce(page, APP_INFO_DRAW, "if (FirstRunWords.appInfoOffered(shown.page, shown.state)) page.addView(appInfoButton(onTap))")),
            "not drawn before step three",
        )
        assertFires(
            "the button before the intro line",
            restrictedProblemsIn(editOnce(page, APP_INFO_DRAW, "if (line == SetupTexts.RESTRICTED_INTRO && FirstRunWords.appInfoOffered(shown.page, shown.state)) page.addView(appInfoButton(onTap))")),
            "not drawn before step three",
        )
        assertFires(
            "the button drawn twice",
            restrictedProblemsIn(editOnce(page, APP_INFO_DRAW, APP_INFO_DRAW + "\n            page.addView(appInfoButton(onTap))")),
            "not drawn once",
        )
        assertFires(
            "the button drawn after the line",
            restrictedProblemsIn("for (line in restricted) {\n    page.addView(bodyText(line))\n    page.addView(appInfoButton(onTap))\n}\n"),
            "comes after",
        )
    }

    @Test
    fun `the extra lines outside the restricted help stay muted`() {
        assertEquals("the extra lines of the real page", emptyList<String>(), limitsProblemsIn(page))
        assertFires(
            "an extra line drawn in the body words",
            limitsProblemsIn(editOnce(page, EXTRAS_DRAW, EXTRAS_DRAW.replace("mutedText(extra)", "bodyText(extra)"))),
            "not drawn muted",
        )
    }

    @Test
    fun `the app info button is the neutral button with the app info words and sends the app info tap`() {
        assertEquals("the app info button of the real page", emptyList<String>(), buttonProblemsIn(page))
        assertFires(
            "the button with another word",
            buttonProblemsIn(editOnce(page, APP_INFO_WORDS, "FirstRunWords.buttonFor(OpenAction.REQUEST_MICROPHONE), theme)")),
            "app info words",
        )
        assertFires(
            "the tap sends another action",
            buttonProblemsIn(editOnce(page, APP_INFO_TAP, "button.setOnClickListener { onTap(OpenAction.REQUEST_MICROPHONE) }")),
            "app info tap",
        )
        assertFires("no button function", buttonProblemsIn("val x = 1\n"), "not built")
    }
}
