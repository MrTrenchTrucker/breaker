package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins where the tile host starts the keyword model download (issue #16). The tile host is Android code that no
 * JVM test can run, so the rules read the real file with comments and literal text removed by the shared scanner.
 * Each rule holds on the real file, fires on at least two edited samples and stays quiet on a harmless edit; an
 * edit whose target text is missing fails by name. The behaviour of the classes it wires is proven by
 * `KeywordAutoDownloadTest`.
 */
internal class KeywordDownloadWiringGateTest {

    private val host: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"

    private class Rule(val name: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)

    private fun count(code: String, pattern: String): Int = Regex(pattern).findAll(code).count()

    private val rules: List<Rule> = listOf(
        Rule("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND") { code ->
            count(code, """\bprivate\s+val\s+keywordDownloader\s*=\s*keywordDownloaderFor\s*\(\s*root\s*\.\s*modelStore\s*,\s*modelBackground\s*,\s*main\s*,\s*appMeteredNow\s*\(\s*context\s*\)\s*\)""") == 1 &&
                count(code, """\bkeywordDownloaderFor\s*\(""") == 1
        },
        Rule("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK") { code ->
            count(code, """\bKeywordAutoDownload\s*\(\s*installed\s*=\s*\{\s*keywordModelInstalled\s*\(\s*root\s*\.\s*modelStore\s*\)\s*\}\s*,\s*metered\s*=\s*appMeteredNow\s*\(\s*context\s*\)\s*,\s*request\s*=\s*\{\s*onFinished\s*->\s*keywordDownloader\s*\.\s*requestDownload\s*\(\s*KEYWORD_MODEL_ID\s*,\s*onFinished\s*\)\s*\}\s*,?\s*\)""") == 1
        },
        Rule("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD") { code ->
            count(code, """\btoCoordinator\s*\{\s*it\s*\.\s*onArmedChanged\s*\(\s*armed\s*\)\s*\}\s*main\s*\.\s*post\s*\{\s*if\s*\(\s*armed\s*\)\s*keywordAuto\s*\.\s*maybeStart\s*\(\s*\)\s*\}""") == 1 &&
                count(code, """\bdownloader\s*\.\s*requestDownload\s*\(\s*thenOnDone\s*\(\s*\{\s*\}\s*\)\s*\{\s*keywordAuto\s*\.\s*maybeStart\s*\(\s*\)\s*\}\s*\)""") == 1 &&
                count(code, """\bdownloader\s*\.\s*requestDownload\s*\(\s*id\s*,\s*thenOnDone\s*\(\s*onFinished\s*\)\s*\{\s*keywordAuto\s*\.\s*maybeStart\s*\(\s*\)\s*\}\s*\)""") == 1 &&
                count(code, """\bdownloader\s*\.\s*requestDownload\s*\(""") == 2 &&
                count(code, """\bkeywordAuto\s*\.\s*maybeStart\s*\(""") == 3
        },
    )

    private val byName: Map<String, Rule> = rules.associateBy { it.name }

    private val firing: List<Sample> = listOf(
        Sample("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", "root.modelStore, modelBackground, main, appMeteredNow(context))", "root.modelStore, SerialBackground(\"keyword\"), main, appMeteredNow(context))"),
        Sample("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", "root.modelStore, modelBackground, main, appMeteredNow(context))", "root.modelStore, modelBackground, main, { false })"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "metered = appMeteredNow(context),\n        request", "metered = { false },\n        request"),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "installed = { keywordModelInstalled(root.modelStore) }", "installed = { false }"),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "        main.post { if (armed) keywordAuto.maybeStart() }\n", ""),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "downloader.requestDownload(id, thenOnDone(onFinished) { keywordAuto.maybeStart() })", "downloader.requestDownload(id, onFinished)"),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "downloader.requestDownload(thenOnDone({}) { keywordAuto.maybeStart() })", "downloader.requestDownload()"),
    )

    private val quiet: List<Sample> = listOf(
        Sample("KEYWORD_DOWNLOADER_SHARES_THE_MODEL_BACKGROUND", "private val keywordDownloader =", "// keywordDownloaderFor(x)\n    private val keywordDownloader ="),
        Sample("KEYWORD_AUTO_READS_THE_STORE_AND_THE_NETWORK", "request = { onFinished -> keywordDownloader.requestDownload(KEYWORD_MODEL_ID, onFinished) },", "request = { onFinished -> keywordDownloader.requestDownload(KEYWORD_MODEL_ID, onFinished) }"),
        Sample("KEYWORD_DOWNLOAD_STARTS_ON_ARM_AND_AFTER_EACH_SPEECH_DOWNLOAD", "        main.post { if (armed) keywordAuto.maybeStart() }\n", "        main.post { if (armed) keywordAuto.maybeStart() } // the keyword model, never on mobile data\n"),
    )

    /** The comment-stripped code of the host, with [old] replaced by [new] when given; fails by name when the text is absent. */
    private fun codeOf(old: String? = null, new: String = ""): String {
        val text = AppSourceFiles.mainFile(host)
        if (old == null) return AppSourceFiles.strip(text).code
        val at = text.indexOf(old)
        check(at >= 0) { "app: a keyword download rule sample lost its text '$old' in $host" }
        return AppSourceFiles.strip(text.substring(0, at) + new + text.substring(at + old.length)).code
    }

    @Test
    fun `every keyword download rule holds on the real file`() {
        assertTrue("app: $host was read as empty", codeOf().isNotBlank())
        for (rule in rules) assertTrue("app: $host breaks rule ${rule.name}", rule.holds(codeOf()))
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
            assertFalse("app: keyword download rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", byName.getValue(sample.rule).holds(codeOf(sample.old, sample.new)))
        }
    }

    @Test
    fun `no keyword download rule fires on a harmless edit`() {
        for (sample in quiet) {
            assertTrue("app: keyword download rule ${sample.rule} fired on the harmless edit '${sample.old}' => '${sample.new}'", byName.getValue(sample.rule).holds(codeOf(sample.old, sample.new)))
        }
    }
}
