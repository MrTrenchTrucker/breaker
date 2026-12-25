package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins that both downloaders ask where a model comes from, and that the screens get the search and the source line. A downloader without sources fetches the address in the
 * registry, which upstream can make stale at any time, and that default would hide a forgotten argument. No JVM test
 * can build the two hosts, so the rules read the real files with comments and literal text removed. Each rule holds
 * on the real file, fires on each edited sample and stays quiet on a harmless edit.
 */
internal class ModelSourcesWiringGateTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"
    private val host: String = dir + "host/TileHost.kt"
    private val keywordHost: String = dir + "host/KeywordHost.kt"
    private val download: String = dir + "wiring/KeywordDownload.kt"
    private val port: String = dir + "wiring/ModelInstallPort.kt"
    private val held: String = dir + "wiring/ModelSources.kt"
    private val launcher: String = dir + "SettingsLauncherActivity.kt"
    private val entry: String = dir + "host/LauncherEntry.kt"
    private val notice: String = dir + "wiring/ForwardingDownloadNotice.kt"

    private class Rule(val name: String, val file: String, val pattern: String) {
        fun holds(code: String): Boolean = Regex(pattern).findAll(code).count() == 1
    }
    private class Sample(val rule: String, val old: String, val new: String)

    private val rules: List<Rule> = listOf(
        Rule("THE_SPEECH_SOURCES_READ_THE_SERVER_ADDRESS", host, """\bval\s+modelSources\s*=\s*(?:\w+\s*\.\s*)*ModelSources\s*\(\s*root\s*\.\s*serverUrl\s*\)"""),
        Rule("THE_SPEECH_DOWNLOADER_ASKS_ITS_SOURCES", host, """\bModelDownloader\s*\((?:(?!\bModelDownloader\b)[^{}])*?\bsources\s*=\s*modelSources\s*,"""),
        Rule("THE_KEYWORD_SOURCES_READ_THE_SERVER_ADDRESS", keywordHost, """\bprivate\s+val\s+sources\s*=\s*ModelSources\s*\(\s*serverUrl\s*\)"""),
        Rule("THE_KEYWORD_DOWNLOADER_GETS_ITS_OWN_SOURCES", keywordHost, """\bkeywordDownloaderFor\s*\(\s*store\s*,\s*sources\s*,"""),
        Rule("THE_KEYWORD_DOWNLOADER_ASKS_ITS_SOURCES", download, """\bQuietDownloadNotice\s*\(\s*bar\s*,\s*onChange\s*\)\s*,\s*sources\s*,?\s*\)"""),
        Rule("THE_ONE_KEYWORD_BUILDER_HANDS_THE_SOURCES_ON", download, """\baskOnMetered\s*=\s*false\s*,\s*sources\s*=\s*sources\s*,?\s*\)"""),
        Rule("THE_INSTALL_PORT_FETCHES_FROM_THE_HELD_SERVER", port, """\bmodelInstallPortFor\s*\(\s*store\s*,\s*HttpModelFetcher\s*\(\s*sources\s*\.\s*endpoint\s*\)\s*\)"""),
        Rule("THE_SOURCE_IS_ASKED_AT_THE_HELD_SERVER", held, """\{\s*endpoint\s*->\s*ModelSource\s*\(\s*endpoint\s*\)\s*::\s*resolve\s*\}"""),
        Rule("THE_SCREENS_READ_THE_LINES_OF_THE_SPEECH_SOURCES", held, """\bcontrol\s*\.\s*showModelSource\s*\{\s*id\s*->\s*app\s*\.\s*tileHost\s*\.\s*modelSources\s*\.\s*lineFor\s*\(\s*id\s*\)\s*\}"""),
        Rule("THE_FIRST_RUN_GETS_THE_SOURCE_LINES", launcher, """\bval\s+view\s*=[^=]*\bcreateFirstRunView\s*\([\s\S]*?\)\s*\.\s*also\s*\{\s*(?:\w+\s*\.\s*)*showModelSourceOn\s*\(\s*app\s*,\s*it\s*\)\s*\}\s*firstRunView\s*=\s*view\b"""),
        Rule("THE_SETTINGS_SCREEN_GETS_THE_SOURCE_LINES", entry, """\bshowModelSourceOn\s*\(\s*app\s*,\s*view\s*\)"""),
        Rule("A_NEW_SETTINGS_VIEW_GETS_THE_RUNNING_DOWNLOAD", entry, """\.\s*also\s*\{\s*view\s*->\s*(?:\w+\s*\.\s*)*showDownloadOn\s*\(\s*app\s*,\s*view\s*\)\s*\}"""),
        Rule("THE_RUNNING_DOWNLOAD_IS_READ_FROM_THE_ONE_NOTICE", notice, """\bfun\s+showDownloadOn\s*\([^)]*\)\s*=\s*app\s*\.\s*tileHost\s*\.\s*forwardingNotice\s*\.\s*showOn\s*\(\s*view\s*\)"""),
        Rule("THE_OPEN_SCREEN_MOVES_DURING_THE_SEARCH", launcher, """\boverride\s+fun\s+looking\s*\(\s*\)\s*\{\s*downloadSentence\s*=\s*null\s*;?\s*downloadControlOf\s*\(\s*firstRunShown\s*,\s*firstRunView\s*,\s*settingsView\s*\)\s*\?\s*\.\s*downloadProgress\s*\(\s*0\s*,\s*0\s*\)\s*\}"""),
    )

    private val byName: Map<String, Rule> = rules.associateBy { it.name }

    private val firing: List<Sample> = listOf(
        Sample("THE_SPEECH_SOURCES_READ_THE_SERVER_ADDRESS", "ModelSources(root.serverUrl)", "ModelSources({ \"\" })"),
        Sample("THE_SPEECH_DOWNLOADER_ASKS_ITS_SOURCES", "        sources = modelSources,\n", ""),
        Sample("THE_SPEECH_DOWNLOADER_ASKS_ITS_SOURCES", "sources = modelSources,", "sources = null,"),
        Sample("THE_KEYWORD_SOURCES_READ_THE_SERVER_ADDRESS", "ModelSources(serverUrl)", "ModelSources({ \"\" })"),
        Sample("THE_KEYWORD_DOWNLOADER_GETS_ITS_OWN_SOURCES", "keywordDownloaderFor(store, sources,", "keywordDownloaderFor(store, ModelSources({ \"\" }),"),
        Sample("THE_KEYWORD_DOWNLOADER_ASKS_ITS_SOURCES", "QuietDownloadNotice(bar, onChange),\n    sources,", "QuietDownloadNotice(bar, onChange),"),
        Sample("THE_ONE_KEYWORD_BUILDER_HANDS_THE_SOURCES_ON", "    sources = sources,\n", ""),
        Sample("THE_INSTALL_PORT_FETCHES_FROM_THE_HELD_SERVER", "HttpModelFetcher(sources.endpoint)", "HttpModelFetcher({ null })"),
        Sample("THE_SOURCE_IS_ASKED_AT_THE_HELD_SERVER", "ModelSource(endpoint)::resolve", "ModelSource({ null })::resolve"),
        Sample("THE_SCREENS_READ_THE_LINES_OF_THE_SPEECH_SOURCES", "app.tileHost.modelSources.lineFor(id)", "null"),
        Sample("THE_FIRST_RUN_GETS_THE_SOURCE_LINES", ".also { dev.breaker.dictation.wiring.showModelSourceOn(app, it) }", ""),
        Sample("THE_SETTINGS_SCREEN_GETS_THE_SOURCE_LINES", ".also { view -> dev.breaker.dictation.wiring.showModelSourceOn(app, view) }", ""),
        Sample("THE_OPEN_SCREEN_MOVES_DURING_THE_SEARCH", "override fun looking() { downloadSentence = null; ", "override fun looking() { "),
        Sample("THE_OPEN_SCREEN_MOVES_DURING_THE_SEARCH", "override fun looking()", "fun search()"),
        Sample("A_NEW_SETTINGS_VIEW_GETS_THE_RUNNING_DOWNLOAD", ".also { view -> dev.breaker.dictation.wiring.showDownloadOn(app, view) }", ""),
        Sample("THE_RUNNING_DOWNLOAD_IS_READ_FROM_THE_ONE_NOTICE", "= app.tileHost.forwardingNotice.showOn(view)", "= Unit"),
    )

    private val quiet: List<Sample> = listOf(
        Sample("THE_SPEECH_SOURCES_READ_THE_SERVER_ADDRESS", "ModelSources(root.serverUrl)", "ModelSources( root.serverUrl )"),
        Sample("THE_SPEECH_DOWNLOADER_ASKS_ITS_SOURCES", "sources = modelSources,", "sources = modelSources, // sources = null"),
        Sample("THE_KEYWORD_SOURCES_READ_THE_SERVER_ADDRESS", "ModelSources(serverUrl)", "ModelSources( serverUrl )"),
        Sample("THE_KEYWORD_DOWNLOADER_GETS_ITS_OWN_SOURCES", "keywordDownloaderFor(store, sources,", "keywordDownloaderFor( store, sources ,"),
        Sample("THE_KEYWORD_DOWNLOADER_ASKS_ITS_SOURCES", "QuietDownloadNotice(bar, onChange),\n    sources,", "QuietDownloadNotice(bar, onChange), sources"),
        Sample("THE_ONE_KEYWORD_BUILDER_HANDS_THE_SOURCES_ON", "    sources = sources,\n", "    sources = sources\n"),
        Sample("THE_INSTALL_PORT_FETCHES_FROM_THE_HELD_SERVER", "HttpModelFetcher(sources.endpoint)", "HttpModelFetcher( sources.endpoint )"),
        Sample("THE_SOURCE_IS_ASKED_AT_THE_HELD_SERVER", "ModelSource(endpoint)::resolve", "ModelSource( endpoint )::resolve"),
        Sample("THE_SCREENS_READ_THE_LINES_OF_THE_SPEECH_SOURCES", "modelSources.lineFor(id)", "modelSources.lineFor( id )"),
        Sample("THE_FIRST_RUN_GETS_THE_SOURCE_LINES", "showModelSourceOn(app, it) }", "showModelSourceOn( app, it ) }"),
        Sample("THE_SETTINGS_SCREEN_GETS_THE_SOURCE_LINES", "showModelSourceOn(app, view)", "showModelSourceOn( app, view )"),
        Sample("THE_OPEN_SCREEN_MOVES_DURING_THE_SEARCH", "override fun looking() { downloadSentence = null; ", "override fun looking() { downloadSentence = null /* no words yet */; "),
        Sample("A_NEW_SETTINGS_VIEW_GETS_THE_RUNNING_DOWNLOAD", "showDownloadOn(app, view)", "showDownloadOn( app, view )"),
        Sample("THE_RUNNING_DOWNLOAD_IS_READ_FROM_THE_ONE_NOTICE", "forwardingNotice.showOn(view)", "forwardingNotice.showOn( view )"),
    )

    /** The comment-stripped code of [file], with [old] replaced by [new] when given; fails by name when the text is absent. */
    private fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text = AppSourceFiles.mainFile(file)
        if (old == null) return AppSourceFiles.strip(text).code
        val at = text.indexOf(old)
        check(at >= 0) { "app: a model source sample lost its text '$old' in $file" }
        return AppSourceFiles.strip(text.substring(0, at) + new + text.substring(at + old.length)).code
    }

    @Test
    fun `every model source rule holds on the real file`() {
        for (rule in rules) assertTrue("app: ${rule.file} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
    }

    @Test
    fun `every model source rule fires on its edited samples and stays quiet on a harmless edit`() {
        assertEquals("app: the rules with a firing sample", byName.keys, firing.map { it.rule }.toSet())
        assertEquals("app: the rules with a quiet sample", byName.keys, quiet.map { it.rule }.toSet())
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse("app: ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
        for (sample in quiet) {
            val rule = byName.getValue(sample.rule)
            assertTrue("app: ${sample.rule} fired on the harmless edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }
}
