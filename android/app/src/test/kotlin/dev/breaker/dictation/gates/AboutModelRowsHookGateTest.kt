package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the model rows' hook in `InfoScreensWiring`: attached when About opens, asked after the app's own check,
 * released when the screen closes, compared by the digest on the phone with the user's own server only, and updated
 * through the ordinary downloads. The real file is read with comments and literal text removed by the shared scanner.
 */
internal class AboutModelRowsHookGateTest {

    private val path: String = "kotlin/dev/breaker/dictation/wiring/InfoScreensWiring.kt"

    private class Rule(val name: String, val pattern: String) {
        fun holds(code: String): Boolean = Regex(pattern).findAll(code).count() == 1
    }

    private val rules: List<Rule> = listOf(
        Rule("ATTACHED_WHEN_ABOUT_OPENS", """\bval\s+models\s*=\s*aboutModels\s*\(\s*control\s*\)\s*\.\s*also\s*\{\s*it\s*\.\s*attach\s*\(\s*\)\s*\}\s*aboutModelRows\s*=\s*models\b"""),
        Rule("ASKED_AFTER_THE_APPS_CHECK", """\bAboutControlWiring\s*\([^()]*\)\s*\.\s*also\s*\{\s*it\s*\.\s*afterCheck\s*=\s*models\s*::\s*ask\s*\}\s*\.\s*also\s*\{\s*it\s*\.\s*bind\s*\(\s*\)\s*\}"""),
        Rule("RELEASED_ON_CLOSE", """\bfun\s+closeInfo\s*\(\s*\)\s*\{[^}]*\baboutModelRows\s*\?\s*\.\s*release\s*\(\s*\)\s*aboutModelRows\s*=\s*null\b"""),
        Rule("COMPARED_BY_THE_DIGEST_ON_THE_PHONE", """\bcomparableModels\s*\(\s*root\s*\.\s*settingsStore\s*\.\s*load\s*\(\s*\)\s*\.\s*modelSize\s*,\s*root\s*\.\s*modelStore\s*::\s*installedDigest\s*\)"""),
        Rule("ASKED_AT_THE_SERVER_ADDRESS", """\bModelSource\s*\{\s*originOf\s*\(\s*root\s*\.\s*serverUrl\s*\(\s*\)\s*\)\s*\}"""),
        Rule("ONLY_THE_SERVER_IS_ASKED", """\bnewer\s*=\s*\{\s*entry\s*,\s*digest\s*->\s*source\s*\.\s*newerOnServer\s*\(\s*entry\s*,\s*digest\s*\)\s*\}"""),
        Rule("THE_PHRASES_USE_THEIR_OWN_PRESS", """\bif\s*\(\s*id\s*==\s*KEYWORD_MODEL_ID\s*\)\s*app\s*\.\s*tileHost\s*\.\s*phrases\s*\.\s*download\s*\(\s*onFinished\s*\)\s*else\s+app\s*\.\s*tileHost\s*\.\s*requestDownload\s*\(\s*id\s*,\s*onFinished\s*\)"""),
    )

    private val broken: List<Triple<String, String, String>> = listOf(
        Triple("ATTACHED_WHEN_ABOUT_OPENS", ".also { it.attach() }", ""),
        Triple("ASKED_AFTER_THE_APPS_CHECK", ".also { it.afterCheck = models::ask }", ""),
        Triple("RELEASED_ON_CLOSE", "aboutModelRows?.release()", ""),
        Triple("COMPARED_BY_THE_DIGEST_ON_THE_PHONE", "root.modelStore::installedDigest", "{ null }"),
        Triple("ASKED_AT_THE_SERVER_ADDRESS", "ModelSource { originOf(root.serverUrl()) }", "ModelSource { null }"),
        Triple("ONLY_THE_SERVER_IS_ASKED", "source.newerOnServer(entry, digest)", "null"),
        Triple("THE_PHRASES_USE_THEIR_OWN_PRESS", "if (id == KEYWORD_MODEL_ID) app.tileHost.phrases.download(onFinished) else ", ""),
    )

    private fun problems(code: String): List<String> = rules.filterNot { it.holds(code) }.map { it.name }

    private fun realCode(): String = AppSourceFiles.strip(AppSourceFiles.mainFile(path)).code

    @Test
    fun `the real hook keeps every rule`() {
        assertEquals("app: the About model rows' hook breaks a rule", emptyList<String>(), problems(realCode()))
    }

    @Test
    fun `each broken form of the hook breaks its rule`() {
        val real = realCode()
        assertEquals("app: every rule has a broken form", rules.map { it.name }, broken.map { it.first })
        for ((rule, from, to) in broken) {
            assertTrue("app: the planted edit of \"$from\" did not change the file", real.contains(from))
            assertEquals(listOf(rule), problems(real.replace(from, to)))
        }
    }
}
