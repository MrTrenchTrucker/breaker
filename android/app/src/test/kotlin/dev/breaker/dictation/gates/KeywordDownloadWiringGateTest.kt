package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins where the tile host starts the keyword model download (issue #16) and how `KeywordHost` builds it. Both are Android code that no
 * JVM test can run, so the rules read the real files with comments and literal text removed by the shared scanner.
 * Each rule holds on the real file, fires on at least two edited samples and stays quiet on a harmless edit; an
 * edit whose target text is missing fails by name. The behaviour of the classes it wires is proven by
 * `KeywordAutoDownloadTest`.
 */
internal class KeywordDownloadWiringGateTest {

    private val host: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"
    private val keywordHost: String = "kotlin/dev/breaker/dictation/host/KeywordHost.kt"

    private class Rule(val name: String, val file: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)

    private fun count(code: String, pattern: String): Int = Regex(pattern).findAll(code).count()

    private val rules: List<Rule> = listOf(
        Rule("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", host) { code ->
            count(code, """\bprivate\s+val\s+keyword\s*=\s*KeywordHost\s*\(\s*context\s*,\s*root\s*\.\s*modelStore\s*,\s*modelBackground\s*,\s*main\s*,\s*root\s*\.\s*serverUrl\s*\)""") == 1 &&
                count(code, """\bKeywordHost\s*\(""") == 1
        },
        Rule("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", keywordHost) { code ->
            count(code, """\bprivate\s+val\s+downloader\s*=\s*keywordDownloaderFor\s*\(\s*store\s*,\s*sources\s*,\s*modelBackground\s*,\s*main\s*,\s*KeywordBar\s*\.\s*late\s*\{\s*phrases\s*\}\s*,\s*appMeteredNow\s*\(\s*context\s*\)\s*\)""") == 1 &&
                count(code, """\bKeywordAutoDownload\s*\(\s*installed\s*=\s*\{\s*keywordModelInstalled\s*\(\s*store\s*\)\s*\}\s*,\s*metered\s*=\s*appMeteredNow\s*\(\s*context\s*\)\s*,\s*request\s*=\s*\{\s*onFinished\s*->\s*downloader\s*\.\s*requestDownload\s*\(\s*KEYWORD_MODEL_ID\s*,\s*thenOnDone\s*\(\s*onFinished\s*\)\s*\{\s*onDone\s*\(\s*\)\s*\}\s*\)\s*\}\s*,?\s*\)""") == 1 &&
                count(code, """\bfun\s+afterSpeech\s*\(\s*onFinished\s*:\s*\(\s*DownloadOutcome\s*\)\s*->\s*Unit\s*\)\s*:\s*\(\s*DownloadOutcome\s*\)\s*->\s*Unit\s*=\s*thenOnDone\s*\(\s*onFinished\s*\)\s*\{\s*maybeStart\s*\(\s*\)\s*\}""") == 1
        },
        Rule("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", host) { code ->
            count(code, """\btoCoordinator\s*\{\s*it\s*\.\s*onArmedChanged\s*\(\s*armed\s*\)\s*\}\s*main\s*\.\s*post\s*\{\s*if\s*\(\s*armed\s*\)\s*keyword\s*\.\s*maybeStart\s*\(\s*\)\s*\}""") == 1 &&
                count(code, """\bdownloader\s*\.\s*requestDownload\s*\(\s*keyword\s*\.\s*afterSpeech\s*\{\s*\}\s*\)""") == 1 &&
                count(code, """\bdownloader\s*\.\s*requestDownload\s*\(\s*id\s*,\s*keyword\s*\.\s*afterSpeech\s*\(\s*onFinished\s*\)\s*\)""") == 1 &&
                count(code, """\bdownloader\s*\.\s*requestDownload\s*\(""") == 2 &&
                count(code, """\bkeyword\s*\.\s*maybeStart\s*\(""") == 2
        },
        Rule("KEYWORD_REPORTS_REACH_THE_BAR_OF_THE_PHRASES", keywordHost) { code ->
            count(code, """\bkeywordDownloaderFor\s*\([^{}]*\bKeywordBar\s*\.\s*late\s*\{\s*phrases\s*\}\s*,""") == 1
        },
    )

    private val byName: Map<String, Rule> = rules.associateBy { it.name }

    private val firing: List<Sample> = listOf(
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "thenOnDone(onFinished) { onDone() }", "onFinished"),
        Sample("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", "KeywordHost(context, root.modelStore, modelBackground, main, root.serverUrl)", "KeywordHost(context, root.modelStore, SerialBackground(\"keyword\"), main, root.serverUrl)"),
        Sample("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", "KeywordHost(context, root.modelStore, modelBackground, main, root.serverUrl)", "KeywordHost(context, LocalModelStore(context.filesDir), modelBackground, main, root.serverUrl)"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "metered = appMeteredNow(context),\n        request", "metered = { false },\n        request"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "installed = { keywordModelInstalled(store) }", "installed = { false }"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "keywordDownloaderFor(store, sources, modelBackground, main, KeywordBar.late { phrases }, appMeteredNow(context))", "keywordDownloaderFor(store, sources, modelBackground, main, KeywordBar.late { phrases }, { false })"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "main, KeywordBar.late { phrases }, appMeteredNow(context)", "main, appMeteredNow(context)"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "thenOnDone(onFinished) { maybeStart() }", "onFinished"),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "        main.post { if (armed) keyword.maybeStart() }\n", ""),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "downloader.requestDownload(id, keyword.afterSpeech(onFinished))", "downloader.requestDownload(id, onFinished)"),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "downloader.requestDownload(keyword.afterSpeech {})", "downloader.requestDownload()"),
        Sample("KEYWORD_REPORTS_REACH_THE_BAR_OF_THE_PHRASES", "KeywordBar.late { phrases }", "KeywordBar.NONE"),
        Sample("KEYWORD_REPORTS_REACH_THE_BAR_OF_THE_PHRASES", "KeywordBar.late { phrases }", "KeywordBar.late { KeywordBar.NONE }"),
        Sample("KEYWORD_REPORTS_REACH_THE_BAR_OF_THE_PHRASES", "main, KeywordBar.late { phrases }, appMeteredNow(context)", "main, appMeteredNow(context)"),
    )

    private val quiet: List<Sample> = listOf(
        Sample("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", "private val keyword =", "// KeywordHost(x)\n    private val keyword ="),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "request = { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, thenOnDone(onFinished) { onDone() }) },", "request = { onFinished -> downloader.requestDownload(KEYWORD_MODEL_ID, thenOnDone(onFinished) { onDone() }) }"),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "        main.post { if (armed) keyword.maybeStart() }\n", "        main.post { if (armed) keyword.maybeStart() } // the keyword model, never on mobile data\n"),
        Sample("KEYWORD_REPORTS_REACH_THE_BAR_OF_THE_PHRASES", "KeywordBar.late { phrases }", "KeywordBar.late { /* made below */ phrases }"),
    )

    /** The comment-stripped code of the rule's file, with [old] replaced by [new] when given; fails by name when the text is absent. */
    private fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text = AppSourceFiles.mainFile(file)
        if (old == null) return AppSourceFiles.strip(text).code
        val at = text.indexOf(old)
        check(at >= 0) { "app: a keyword download rule sample lost its text '$old' in $file" }
        return AppSourceFiles.strip(text.substring(0, at) + new + text.substring(at + old.length)).code
    }

    @Test
    fun `every keyword download rule holds on the real file`() {
        for (rule in rules) {
            assertTrue("app: ${rule.file} was read as empty", codeOf(rule.file).isNotBlank())
            assertTrue("app: ${rule.file} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
        }
    }

    @Test
    fun `the firing samples cover each rule at least twice and each rule has a quiet sample`() {
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", rules.map { it.name }.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val hits = firing.count { it.rule == rule.name }
            assertTrue("app: keyword download rule ${rule.name} needs at least two firing samples, has $hits", hits >= 2)
            assertTrue("app: keyword download rule ${rule.name} has no quiet sample", quiet.any { it.rule == rule.name })
        }
    }

    @Test
    fun `every keyword download rule fires on each of its edited samples`() {
        for (sample in firing) {
            assertFalse("app: keyword download rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", byName.getValue(sample.rule).let { it.holds(codeOf(it.file, sample.old, sample.new)) })
        }
    }

    @Test
    fun `no keyword download rule fires on a harmless edit`() {
        for (sample in quiet) {
            assertTrue("app: keyword download rule ${sample.rule} fired on the harmless edit '${sample.old}' => '${sample.new}'", byName.getValue(sample.rule).let { it.holds(codeOf(it.file, sample.old, sample.new)) })
        }
    }
}
