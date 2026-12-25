package dev.breaker.dictation.ui.screen.onboarding

import dev.breaker.dictation.ui.gate.MAIN_SOURCES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * A model comes from the user's own server when an address is set, and from GitHub when none is set or the server does
 * not answer. So no text a user reads may say that a model comes only from one of the two, or that one is not used.
 * Every string in the main code of this module is read, not a list of names, so a text added later is held to it too.
 */

/** A string, a character or a comment, found in one pass so that none of them hides inside another. */
private val TOKEN = Regex("""\"\"\"[\s\S]*?\"\"\"|"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)+'|//[^\n]*|/\*[\s\S]*?\*/""")

private val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")

private val SOURCE_NAME = Regex("""\b(github|servers?)\b""", RegexOption.IGNORE_CASE)
private val MODEL_NAME = Regex("""\b(models?|phrases|speech library|download\w*)\b""", RegexOption.IGNORE_CASE)
private val LIMIT = Regex("""\b(only|not used)\b""", RegexOption.IGNORE_CASE)

/** The texts of [source] as a user reads them: literals joined by a plus sign are one text. */
private fun textsIn(source: String): List<String> {
    val texts = mutableListOf<String>()
    var end = 0
    for (token in TOKEN.findAll(source)) {
        if (!token.value.startsWith("\"")) continue
        val between = COMMENT.replace(source.substring(end, token.range.first), "").trim()
        val text = token.value.trim('"')
        if (between == "+" && texts.isNotEmpty()) texts[texts.lastIndex] += text else texts.add(text)
        end = token.range.last + 1
    }
    return texts
}

/** Whether [text] speaks of a model or a download and names the server or GitHub. */
private fun namesASource(text: String): Boolean = SOURCE_NAME.containsMatchIn(text) && MODEL_NAME.containsMatchIn(text)

/** The texts that name a source of a model and rule the other one out. */
private fun limitedTo(texts: List<String>): List<String> = texts.filter { namesASource(it) && LIMIT.containsMatchIn(it) }

/** No text of this module says that a model comes only from the server or only from GitHub. */
class ModelSourceWordsTest {
    private val texts: List<String> = MAIN_SOURCES.flatMap { (_, source) -> textsIn(source) }

    @Test
    fun `no text says that a model comes only from one source`() {
        assertEquals("texts that rule a source out", emptyList<String>(), limitedTo(texts))
    }

    @Test
    fun `the scan reads the joined texts of the module, the model step sentence among them`() {
        assertTrue("the model step sentence was not read as one text", SetupTexts.MODEL_STEP_LINE in texts)
        assertTrue("the model step sentence was not taken for a text about a source", namesASource(SetupTexts.MODEL_STEP_LINE))
    }

    @Test
    fun `a text that rules a source out is caught, and a text about something else is left alone`() {
        val joined = "val a = \"Downloads the model from GitHub. \" + // why\n \"Your server is not used.\""
        assertEquals(listOf("Downloads the model from GitHub. Your server is not used."), limitedTo(textsIn(joined)))
        assertEquals(1, limitedTo(textsIn("val b = \"The voice phrases come only from your server.\"")).size)
        assertEquals(1, limitedTo(textsIn("val c = \"Models are downloaded from GitHub ONLY.\"")).size)
        assertEquals(emptyList<String>(), limitedTo(textsIn("// the model comes only from GitHub\nval d = \"Kept only on your server.\"")))
    }
}
