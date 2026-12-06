package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the tile host's wiring of issue #718 (ADR-054): the tile coordinator gets the one record gate, the
 * record gate is built over the shared model store with the selected id, the Home mic asks the same gate, and
 * the model downloader gets the Android metered reader. Each rule holds on the real files, fires on an edited
 * sample, and stays quiet on a harmless spacing change.
 */
internal class RecordGateWiringGateTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"
    private val host: String = AppSourceFiles.mainFile(dir + "host/TileHost.kt")
    private val activity: String = AppSourceFiles.mainFile(dir + "SettingsLauncherActivity.kt")

    private class Rule(val name: String, val file: String, val pattern: Regex)

    private val rules: List<Rule> = listOf(
        Rule("TILE_GATE_IS_THE_RECORD_GATE", "host", Regex("""\btakeWorker\s*,[\s\S]{0,400}?,\s*recordReady\s*,\s*notifications\s*,""")),
        Rule("RECORD_GATE_IS_OVER_THE_SELECTED_MODEL", "host", Regex("""\bval\s+recordReady\s*:\s*RecordReady\s*=\s*RecordReady\s*\(\s*StoreModelReady\s*\(\s*root\s*\.\s*modelStore\s*,\s*selectedId\s*\)\s*,""")),
        Rule("RECORD_GATE_REFRESHES_ON_A_REFUSAL", "host", Regex("""\bonRefused\s*=\s*\{\s*root\s*\.\s*refreshProbeInBackground\s*\(\s*\)\s*\}""")),
        Rule("DOWNLOADER_GETS_THE_METERED_READER", "host", Regex("""\bnotice\s*=\s*forwardingNotice\s*,\s*metered\s*=\s*appMeteredNow\s*\(\s*context\s*\)\s*,""")),
        Rule("HOME_ASKS_THE_SAME_GATE", "activity", Regex("""\brefusal\s*=\s*\{\s*app\s*\.\s*tileHost\s*\.\s*recordReady\s*\.\s*refusal\s*\(\s*\)\s*\}""")),
    )

    private fun text(file: String, hostText: String = host, activityText: String = activity): String =
        AppSourceFiles.strip(if (file == "host") hostText else activityText).code

    private fun holds(rule: Rule, hostText: String = host, activityText: String = activity): Boolean =
        rule.pattern.findAll(text(rule.file, hostText, activityText)).count() == 1

    private class Sample(val rule: String, val old: String, val new: String)

    private val firing: List<Sample> = listOf(
        Sample("TILE_GATE_IS_THE_RECORD_GATE", "            recordReady,\n            notifications,", "            StoreModelReady(root.modelStore, selectedId),\n            notifications,"),
        Sample("RECORD_GATE_IS_OVER_THE_SELECTED_MODEL", "        StoreModelReady(root.modelStore, selectedId),\n        mode =", "        StoreModelReady(root.modelStore) { \"small\" },\n        mode ="),
        Sample("RECORD_GATE_REFRESHES_ON_A_REFUSAL", "onRefused = { root.refreshProbeInBackground() },", "onRefused = { },"),
        Sample("DOWNLOADER_GETS_THE_METERED_READER", "metered = appMeteredNow(context),", "metered = { false },"),
        Sample("DOWNLOADER_GETS_THE_METERED_READER", "        metered = appMeteredNow(context),\n", ""),
        Sample("HOME_ASKS_THE_SAME_GATE", "refusal = { app.tileHost.recordReady.refusal() },", "refusal = { null },"),
    )

    @Test
    fun `every rule holds on the real files`() {
        val broken = rules.filter { !holds(it) }.map { it.name }
        assertEquals("app: record gate wiring rules that do not hold", emptyList<String>(), broken)
    }

    @Test
    fun `every rule fires on its edited sample`() {
        for (sample in firing) {
            val rule = rules.single { it.name == sample.rule }
            val source = if (rule.file == "host") host else activity
            assertTrue("app: the sample text for ${sample.rule} is not in the real file", source.contains(sample.old))
            val edited = source.replaceFirst(sample.old, sample.new)
            val stillHolds = if (rule.file == "host") holds(rule, hostText = edited) else holds(rule, activityText = edited)
            assertTrue("app: ${sample.rule} did not fire on its edited sample", !stillHolds)
        }
    }

    @Test
    fun `a harmless spacing change keeps every rule quiet`() {
        val spaced = host.replace("metered = appMeteredNow(context),", "metered  =  appMeteredNow( context ),")
            .replace("onRefused = { root.refreshProbeInBackground() },", "onRefused = {  root.refreshProbeInBackground()  },")
        val broken = rules.filter { !holds(it, hostText = spaced) }.map { it.name }
        assertEquals("app: a spacing change must not break a rule", emptyList<String>(), broken)
    }
}
