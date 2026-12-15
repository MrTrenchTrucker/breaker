package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import dev.breaker.dictation.gates.Stripped
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pins on the install bridge and on the folder it shares with the keyword source. Each rule reads the code
 * of a real file with its comments and string literals cut out and white space removed, and each rule is proven on
 * its own samples: two sources that break it and one that does not.
 */
class UserModelInstallPinsTest {

    private val bridgeFile: String = "kotlin/dev/breaker/dictation/wiring/UserModelInstall.kt"
    private val keywordFile: String = "kotlin/dev/breaker/dictation/wiring/KeywordPhraseSource.kt"

    private class Rule(
        val name: String,
        val holds: (Stripped, String) -> Boolean,
        val broken: List<String>,
        val quiet: String,
    )

    private fun squeezed(code: String): String = code.replace(Regex("\\s+"), "")

    private val rules: List<Rule> = listOf(
        Rule(
            "the install and the removal are each one block of the background",
            { _, code -> code.contains("background.submit{done(installNow(model))}") && code.contains("background.submit{done(removeNow())}") },
            listOf(
                "fun install(model: M, done: (R) -> Unit) { done(installNow(model)) } fun remove(done: (R) -> Unit) { background.submit { done(removeNow()) } }",
                "fun install(model: M, done: (R) -> Unit) { background.submit { done(installNow(model)) } } fun remove(done: (R) -> Unit) { background.submit { removeNow() } }",
            ),
            "fun install(model: M, done: (R) -> Unit) { background.submit { done(installNow(model)) } } fun remove(done: (R) -> Unit) { background.submit { done(removeNow()) } }",
        ),
        Rule(
            "idle is quieted before the store and let go again in a finally on both paths",
            { _, code ->
                code.contains("pauseIdle()when(valanswer:UserInstall=slot.install(model))") &&
                    code.contains("pauseIdle()if(slot.remove())") &&
                    Regex("finally\\{resume\\(\\)\\}").findAll(code).count() == 2
            },
            listOf(
                "try { when (val answer: UserInstall = slot.install(model)) { } pauseIdle() } finally { resume() } try { pauseIdle() if (slot.remove()) {} } finally { resume() }",
                "try { pauseIdle() when (val answer: UserInstall = slot.install(model)) { } } finally { resume() } try { pauseIdle() if (slot.remove()) {} } catch (e: Exception) { }",
            ),
            "try { pauseIdle() when (val answer: UserInstall = slot.install(model)) { } } finally { resume() } try { pauseIdle() if (slot.remove()) {} } finally { resume() }",
        ),
        Rule(
            "the bridge names no folder of its own and asks the one store factory",
            { s, code ->
                !s.literals.contains("user-keywords") && !code.contains("UserKeywordStore(File(") &&
                    code.contains("StoreUserKeywordSlot(userKeywordStore(filesDir))")
            },
            listOf(
                "val slot = StoreUserKeywordSlot(UserKeywordStore(File(filesDir, \"user-keywords\")))",
                "val slot = StoreUserKeywordSlot(UserKeywordStore(File(filesDir, USER_KEYWORDS_FOLDER)))",
            ),
            "val slot = StoreUserKeywordSlot(userKeywordStore(filesDir))",
        ),
        Rule(
            "the keyword source reads the user model from the same store factory",
            { _, code ->
                code.contains("internalfunuserKeywordStore(filesDir:File):UserKeywordStore=UserKeywordStore(File(filesDir,USER_KEYWORDS_FOLDER))") &&
                    code.contains("valuserKeywords=userKeywordStore(filesDir)")
            },
            listOf(
                "internal fun userKeywordStore(filesDir: File): UserKeywordStore = UserKeywordStore(File(filesDir, USER_KEYWORDS_FOLDER)) fun source() { val userKeywords = UserKeywordStore(File(filesDir, USER_KEYWORDS_FOLDER)) }",
                "internal fun userKeywordStore(filesDir: File): UserKeywordStore = UserKeywordStore(File(filesDir, \"other\")) fun source() { val userKeywords = userKeywordStore(filesDir) }",
            ),
            "internal fun userKeywordStore(filesDir: File): UserKeywordStore = UserKeywordStore(File(filesDir, USER_KEYWORDS_FOLDER)) fun source() { val userKeywords = userKeywordStore(filesDir) }",
        ),
        Rule(
            "the bridge has no sign-out hook, no download and no sentence",
            { s, code ->
                s.literals.isEmpty() && listOf("SignOut", "AuthService", "requestDownload", "SettingsStore").none { code.contains(it) }
            },
            listOf(
                "class B { fun hook(handler: SignOutHandler) { } }",
                "class B { val sentence = \"Model installed\" }",
            ),
            "class B { fun install() { } }",
        ),
    )

    private fun codeOf(source: String): Pair<Stripped, String> {
        val stripped = AppSourceFiles.strip(source)
        return stripped to squeezed(stripped.code)
    }

    private fun realText(name: String): String = AppSourceFiles.mainFile(name)

    private fun fileOf(rule: Rule): String = if (rule.name.startsWith("the keyword source")) keywordFile else bridgeFile

    @Test
    fun `every rule holds on the real source`() {
        for (rule in rules) {
            val (stripped, code) = codeOf(realText(fileOf(rule)))
            assertTrue("app: the real source breaks the rule '${rule.name}'", rule.holds(stripped, code))
        }
    }

    @Test
    fun `every rule fires on two broken samples`() {
        for (rule in rules) {
            assertTrue("app: the rule '${rule.name}' has fewer than two broken samples", rule.broken.size >= 2)
            for (sample in rule.broken) {
                val (stripped, code) = codeOf(sample)
                assertFalse("app: the rule '${rule.name}' did not fire on a broken sample: $sample", rule.holds(stripped, code))
            }
        }
    }

    @Test
    fun `every rule stays quiet on its quiet sample`() {
        for (rule in rules) {
            val (stripped, code) = codeOf(rule.quiet)
            assertTrue("app: the rule '${rule.name}' fired on its quiet sample", rule.holds(stripped, code))
        }
    }
}
