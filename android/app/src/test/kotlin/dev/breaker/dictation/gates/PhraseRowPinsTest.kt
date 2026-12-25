package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the lines that carry the voice phrases through the Android host, which no JVM test can run: the row is drawn
 * again when a keyword download begins or ends, it reads the shipped and the trained model, the opening of the app
 * starts the quiet download, each settings view gets the row, and a pressed fetch has no metered stop. The rules read
 * the real files with comments and literal text removed by the shared scanner. Each rule holds on the real file,
 * fires on at least two edited samples and stays quiet on a harmless edit; an edit whose target text is missing fails
 * by name. The behaviour is proven by `VoicePhrasesTest` and `PhraseStateTest`.
 */
internal class PhraseRowPinsTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"
    private val keywordHost: String = dir + "host/KeywordHost.kt"
    private val host: String = dir + "host/TileHost.kt"
    private val launcher: String = dir + "host/LauncherEntry.kt"
    private val download: String = dir + "wiring/KeywordDownload.kt"

    private class Rule(val name: String, val file: String, val pattern: String) {
        fun holds(code: String): Boolean = Regex(pattern).findAll(code).count() == 1
    }
    private class Sample(val rule: String, val old: String, val new: String)

    private val rules: List<Rule> = listOf(
        Rule("A_KEYWORD_DOWNLOAD_DRAWS_THE_ROW_AGAIN", keywordHost, """\bappMeteredNow\s*\(\s*context\s*\)\s*\)\s*\{\s*main\s*\.\s*post\s*\{\s*phrases\s*\.\s*redraw\s*\(\s*\)\s*\}\s*\}"""),
        Rule("THE_ROW_READS_THE_SHIPPED_AND_THE_TRAINED_MODEL", keywordHost, """\bVoicePhrases\s*\(\s*downloader\s*=\s*downloader\s*,\s*installed\s*=\s*\{\s*keywordModelInstalled\s*\(\s*store\s*\)\s*\}\s*,\s*trained\s*=\s*\{\s*UserKeywordLoader\s*\(\s*userKeywordStore\s*\(\s*context\s*\.\s*filesDir\s*\)\s*\)\s*\.\s*load\s*\(\s*\)\s*is\s+UserKeywordLoad\s*\.\s*Ready\s*\}\s*,\s*metered\s*=\s*appMeteredNow\s*\(\s*context\s*\)\s*,"""),
        Rule("THE_ROW_CARRIES_THE_QUIET_START_AND_THE_DONE_HOOK", keywordHost, """\bquietStart\s*=\s*\{\s*maybeStart\s*\(\s*\)\s*\}\s*,\s*onDone\s*=\s*\{\s*onDone\s*\(\s*\)\s*\}\s*,?\s*\)"""),
        Rule("OPENING_THE_APP_STARTS_THE_QUIET_DOWNLOAD", host, """\bfun\s+setDownloadListener\s*\([^)]*\)\s*\{\s*forwardingNotice\s*\.\s*setListener\s*\(\s*listener\s*\)\s*;?\s*if\s*\(\s*listener\s*!=\s*null\s*\)\s*keyword\s*\.\s*phrases\s*\.\s*onAppOpened\s*\(\s*\)\s*\}"""),
        Rule("EACH_SETTINGS_VIEW_GETS_THE_ROW", launcher, """\.\s*also\s*\{\s*view\s*->\s*showPhrasesOn\s*\(\s*app\s*,\s*view\s*\)\s*\}"""),
        Rule("A_PRESSED_FETCH_HAS_NO_METERED_STOP", download, """\ballowed\s*=\s*modelInstallPortFor\s*\(\s*store\s*,\s*sources\s*\)"""),
    )

    private val byName: Map<String, Rule> = rules.associateBy { it.name }

    private val firing: List<Sample> = listOf(
        Sample("A_KEYWORD_DOWNLOAD_DRAWS_THE_ROW_AGAIN", "{ main.post { phrases.redraw() } }", "{ }"),
        Sample("A_KEYWORD_DOWNLOAD_DRAWS_THE_ROW_AGAIN", "{ main.post { phrases.redraw() } }", "{ phrases.redraw() }"),
        Sample("THE_ROW_READS_THE_SHIPPED_AND_THE_TRAINED_MODEL", "trained = { UserKeywordLoader(userKeywordStore(context.filesDir)).load() is UserKeywordLoad.Ready }", "trained = { false }"),
        Sample("THE_ROW_READS_THE_SHIPPED_AND_THE_TRAINED_MODEL", "UserKeywordLoader(userKeywordStore(context.filesDir)).load() is UserKeywordLoad.Ready", "userKeywordStore(context.filesDir).installedDigest() != null"),
        Sample("THE_ROW_CARRIES_THE_QUIET_START_AND_THE_DONE_HOOK", "quietStart = { maybeStart() }", "quietStart = { auto.maybeStart() }"),
        Sample("THE_ROW_CARRIES_THE_QUIET_START_AND_THE_DONE_HOOK", "onDone = { onDone() },", "onDone = { },"),
        Sample("OPENING_THE_APP_STARTS_THE_QUIET_DOWNLOAD", "; if (listener != null) keyword.phrases.onAppOpened()", ""),
        Sample("OPENING_THE_APP_STARTS_THE_QUIET_DOWNLOAD", "if (listener != null) keyword.phrases.onAppOpened()", "if (listener == null) keyword.phrases.onAppOpened()"),
        Sample("EACH_SETTINGS_VIEW_GETS_THE_ROW", ".also { view -> showPhrasesOn(app, view) }", ""),
        Sample("EACH_SETTINGS_VIEW_GETS_THE_ROW", "showPhrasesOn(app, view)", "showPhrasesOn(app, settingsView)"),
        Sample("A_PRESSED_FETCH_HAS_NO_METERED_STOP", "allowed = modelInstallPortFor(store, sources),", "allowed = modelInstallPortFor(store, HttpModelFetcher(sources.endpoint, cancelled = cancelOnMetered(metered))),"),
        Sample("A_PRESSED_FETCH_HAS_NO_METERED_STOP", "allowed = modelInstallPortFor(store, sources),", "allowed = stopping,"),
    )

    private val quiet: List<Sample> = listOf(
        Sample("A_KEYWORD_DOWNLOAD_DRAWS_THE_ROW_AGAIN", "{ main.post { phrases.redraw() } }", "{ main.post { phrases.redraw() } } // begins or ends"),
        Sample("THE_ROW_READS_THE_SHIPPED_AND_THE_TRAINED_MODEL", "is UserKeywordLoad.Ready }", "is UserKeywordLoad.Ready /* trained */ }"),
        Sample("THE_ROW_CARRIES_THE_QUIET_START_AND_THE_DONE_HOOK", "onDone = { onDone() },", "onDone = { onDone() }"),
        Sample("OPENING_THE_APP_STARTS_THE_QUIET_DOWNLOAD", "keyword.phrases.onAppOpened()", "keyword.phrases.onAppOpened() // asks for the switch"),
        Sample("EACH_SETTINGS_VIEW_GETS_THE_ROW", "showPhrasesOn(app, view)", "showPhrasesOn( app, view )"),
        Sample("A_PRESSED_FETCH_HAS_NO_METERED_STOP", "allowed = modelInstallPortFor(store, sources),", "allowed = modelInstallPortFor(store, sources), // pressed"),
    )

    /** The comment-stripped code of [file], with [old] replaced by [new] when given; fails by name when the text is absent. */
    private fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text = AppSourceFiles.mainFile(file)
        if (old == null) return AppSourceFiles.strip(text).code
        val at = text.indexOf(old)
        check(at >= 0) { "app: a phrase row rule sample lost its text '$old' in $file" }
        return AppSourceFiles.strip(text.substring(0, at) + new + text.substring(at + old.length)).code
    }

    @Test
    fun `every phrase row rule holds on the real file`() {
        for (rule in rules) assertTrue("app: ${rule.file} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
    }

    @Test
    fun `the firing samples cover each rule at least twice and each rule has a quiet sample`() {
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", rules.map { it.name }.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val hits = firing.count { it.rule == rule.name }
            assertTrue("app: phrase row rule ${rule.name} needs at least two firing samples, has $hits", hits >= 2)
            assertTrue("app: phrase row rule ${rule.name} has no quiet sample", quiet.any { it.rule == rule.name })
        }
    }

    @Test
    fun `every phrase row rule fires on each of its edited samples`() {
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse("app: phrase row rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }

    @Test
    fun `no phrase row rule fires on a harmless edit`() {
        for (sample in quiet) {
            val rule = byName.getValue(sample.rule)
            assertTrue("app: phrase row rule ${sample.rule} fired on the harmless edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }
}
