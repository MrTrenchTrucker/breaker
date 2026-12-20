package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins how the app wires idle wake listening (ADR-056). The tile host, the wake host and the launcher entry are
 * Android code that no JVM test can run, so the rules read the real files with comments and literal text removed
 * by the shared scanner. Each rule holds on the real file, fires on at least two edited samples and stays quiet
 * on a harmless edit; an edit whose target text is missing fails by name. The behaviour of the classes it wires
 * is proven by `WakeListeningTest` and `PhraseSendHandlerIdleTest`; the arm, take-end and taken hooks of the tile
 * host are pinned by `HostGateTest`.
 */
internal class WakeWiringGateTest {

    private val host: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"
    private val wakeHost: String = "kotlin/dev/breaker/dictation/host/WakeHost.kt"
    private val launcher: String = "kotlin/dev/breaker/dictation/host/LauncherEntry.kt"

    private class Rule(val name: String, val file: String, val holds: (String) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)

    private fun count(code: String, pattern: String): Int = Regex(pattern).findAll(code).count()

    private val rules: List<Rule> = listOf(
        Rule("A_WAKE_SHOWS_THE_TILE_BEGINS_A_TAKE_AND_CHECKS_AGAIN", host) { code ->
            count(code, """\bwakeListeningFor\s*\(\s*context\s*,\s*root\s*,\s*takeWorker\s*,\s*main\s*,\s*phrase\s*,\s*onWake\s*=\s*\{\s*toCoordinator\s*\{\s*it\s*\.\s*onShake\s*\(\s*\)\s*;\s*it\s*\.\s*onBegin\s*\(\s*\)\s*;\s*wake\s*\.\s*nudge\s*\(\s*\)\s*\}\s*\}\s*\)""") == 1 &&
                count(code, """\bwakeListeningFor\s*\(""") == 1
        },
        Rule("THE_SWITCH_CHECKS_AGAIN_AND_FETCHES_THE_MODEL", host) { code ->
            count(code, """\bfun\s+onWakeSwitchChanged\s*\(\s*on\s*:\s*Boolean\s*\)\s*\{\s*wake\s*\.\s*nudge\s*\(\s*\)\s*;?\s*if\s*\(\s*on\s*\)\s*keyword\s*\.\s*maybeStart\s*\(\s*\)\s*\}""") == 1
        },
        Rule("THE_SENSITIVITY_RESTARTS_THE_IDLE_RUN", host) { code ->
            count(code, """\bfun\s+onSensitivityChanged\s*\(\s*\)\s*\{\s*wake\s*\.\s*restart\s*\(\s*\)\s*\}""") == 1
        },
        Rule("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", launcher) { code ->
            count(code, """\bWakeSwitchSettingsStore\s*\(\s*ProbeRefreshingSettingsStore\s*\([^)]*\{[^}]*\}\s*,?\s*\)\s*,\s*onSensitivityChanged\s*=\s*\{\s*app\s*\.\s*tileHost\s*\.\s*onSensitivityChanged\s*\(\s*\)\s*\}\s*,\s*onListenWhenChanged\s*=\s*\{\s*app\s*\.\s*tileHost\s*\.\s*wake\s*\.\s*nudge\s*\(\s*\)\s*\}\s*\)\s*\{\s*on\s*->\s*app\s*\.\s*tileHost\s*\.\s*onWakeSwitchChanged\s*\(\s*on\s*\)\s*\}""") == 1
        },
        Rule("THE_IDLE_MICROPHONE_IS_THE_ROOTS_ONE_SOURCE_AND_FEEDS_ONLY_THE_IDLE_STREAM", wakeHost) { code ->
            count(code, """\bMicCapture\s*\(\s*root\s*\.\s*micSource\s*,""") == 1 &&
                count(code, """\bmic\s*=\s*PhraseFeedTap\s*\(\s*capture\s*\)\s*\{\s*phrase\s*\.\s*idleStream\s*\(\s*\)\s*\}""") == 1 &&
                count(code, """\bappMicSource\s*\(""") == 0
        },
        Rule("THE_SWITCH_THE_TAKE_AND_THE_GATE_ARE_READ_FROM_THE_APP", wakeHost) { code ->
            count(code, """\bswitchOn\s*=\s*\{\s*root\s*\.\s*settingsStore\s*\.\s*load\s*\(\s*\)\s*\.\s*wakeListening\s*\}""") == 1 &&
                count(code, """\btakeIdle\s*=\s*\{\s*root\s*\.\s*dictation\s*\.\s*runner\s*\.\s*sessionState\s*==\s*DictationState\s*\.\s*IDLE\s*\}""") == 1 &&
                count(code, """\bphrase\s*\.\s*idleGate\s*=\s*wake\b""") == 1 &&
                count(code, """\bbackground\s*=\s*takeWorker\b""") == 1
        },
        Rule("THE_KEYBOARD_READING_CHECKS_IDLE_LISTENING", host) { code ->
            count(code, """\bKeyboardTileWiring\s*\(\s*\{\s*ime\s*,\s*focus\s*,\s*timeMs\s*->\s*c\s*\.\s*onKeyboardReading\s*\(\s*ime\s*,\s*focus\s*,\s*timeMs\s*\)\s*;\s*wake\s*\.\s*nudge\s*\(\s*\)\s*\}\s*,\s*main\s*\)""") == 1
        },
        Rule("THE_KEYBOARD_CONDITION_READS_THE_LISTEN_SETTING_AND_THE_PROBE", wakeHost) { code ->
            count(code, """\bkeyboardOk\s*=\s*\{\s*keyboardAllowsListening\s*\(\s*root\s*\.\s*settingsStore\s*\.\s*load\s*\(\s*\)\s*\.\s*voiceListenWhen\s*,\s*KeyboardProbeReadings\s*\.\s*current\s*\(\s*\)\s*\?\.\s*imeWindow\s*\?:\s*false\s*\)\s*\}""") == 1
        },
        Rule("TAKE_PATH_PHRASE_SEND_HANDLER_NEVER_READS_THE_LISTEN_SETTING", "kotlin/dev/breaker/dictation/wiring/PhraseSendHandler.kt") { code ->
            count(code, """\bvoiceListenWhen\b""") == 0
        },
        Rule("TAKE_PATH_PHRASE_WIRING_NEVER_READS_THE_LISTEN_SETTING", "kotlin/dev/breaker/dictation/wiring/PhraseWiring.kt") { code ->
            count(code, """\bvoiceListenWhen\b""") == 0
        },
        Rule("TAKE_PATH_PHRASE_STREAM_SOURCE_NEVER_READS_THE_LISTEN_SETTING", "kotlin/dev/breaker/dictation/wiring/PhraseStreamSource.kt") { code ->
            count(code, """\bvoiceListenWhen\b""") == 0
        },
        Rule("TAKE_PATH_TILE_SPOKEN_SEND_NEVER_READS_THE_LISTEN_SETTING", "kotlin/dev/breaker/dictation/wiring/TileSpokenSend.kt") { code ->
            count(code, """\bvoiceListenWhen\b""") == 0
        },
    )

    private val byName: Map<String, Rule> = rules.associateBy { it.name }

    private val firing: List<Sample> = listOf(
        Sample("A_WAKE_SHOWS_THE_TILE_BEGINS_A_TAKE_AND_CHECKS_AGAIN", "it.onShake(); it.onBegin(); wake.nudge()", "it.onShake(); wake.nudge()"),
        Sample("A_WAKE_SHOWS_THE_TILE_BEGINS_A_TAKE_AND_CHECKS_AGAIN", "it.onShake(); it.onBegin(); wake.nudge()", "it.onBegin(); wake.nudge()"),
        Sample("A_WAKE_SHOWS_THE_TILE_BEGINS_A_TAKE_AND_CHECKS_AGAIN", "it.onShake(); it.onBegin(); wake.nudge()", "it.onShake(); it.onBegin()"),
        Sample("THE_SWITCH_CHECKS_AGAIN_AND_FETCHES_THE_MODEL", "wake.nudge(); if (on) keyword.maybeStart()", "if (on) keyword.maybeStart()"),
        Sample("THE_SWITCH_CHECKS_AGAIN_AND_FETCHES_THE_MODEL", "wake.nudge(); if (on) keyword.maybeStart()", "wake.nudge()"),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "{ on -> app.tileHost.onWakeSwitchChanged(on) }", "{ _ -> }"),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "val refreshing = WakeSwitchSettingsStore(ProbeRefreshingSettingsStore(", "val refreshing = (ProbeRefreshingSettingsStore("),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", ", onListenWhenChanged = { app.tileHost.wake.nudge() }", ""),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "onListenWhenChanged = { app.tileHost.wake.nudge() }", "onListenWhenChanged = { app.tileHost.onListenWhenChanged() }"),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "onListenWhenChanged = { app.tileHost.wake.nudge() }", "onListenWhenChanged = { app.tileHost.wake.restart() }"),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "{ app.tileHost.onSensitivityChanged() }", "{ }"),
        Sample("THE_SENSITIVITY_RESTARTS_THE_IDLE_RUN", "wake.restart()", "wake.nudge()"),
        Sample("THE_SENSITIVITY_RESTARTS_THE_IDLE_RUN", "wake.restart()", ""),
        Sample("THE_IDLE_MICROPHONE_IS_THE_ROOTS_ONE_SOURCE_AND_FEEDS_ONLY_THE_IDLE_STREAM", "MicCapture(root.micSource,", "MicCapture(appMicSource(context.getSystemService(android.media.AudioManager::class.java)),"),
        Sample("THE_IDLE_MICROPHONE_IS_THE_ROOTS_ONE_SOURCE_AND_FEEDS_ONLY_THE_IDLE_STREAM", "{ phrase.idleStream() }", "{ phrase.currentStream() }"),
        Sample("THE_SWITCH_THE_TAKE_AND_THE_GATE_ARE_READ_FROM_THE_APP", "switchOn = { root.settingsStore.load().wakeListening },", "switchOn = { true },"),
        Sample("THE_SWITCH_THE_TAKE_AND_THE_GATE_ARE_READ_FROM_THE_APP", "    phrase.idleGate = wake\n", ""),
        Sample("THE_SWITCH_THE_TAKE_AND_THE_GATE_ARE_READ_FROM_THE_APP", "sessionState == DictationState.IDLE }", "sessionState != DictationState.RECORDING }"),
        Sample("THE_KEYBOARD_READING_CHECKS_IDLE_LISTENING", "; wake.nudge() }, main)", " }, main)"),
        Sample("THE_KEYBOARD_READING_CHECKS_IDLE_LISTENING", "; wake.nudge() }, main)", "; wake.restart() }, main)"),
        Sample("THE_KEYBOARD_READING_CHECKS_IDLE_LISTENING", "c.onKeyboardReading(ime, focus, timeMs); ", ""),
        Sample("THE_KEYBOARD_CONDITION_READS_THE_LISTEN_SETTING_AND_THE_PROBE", "load().voiceListenWhen,", "load().wakeListening,"),
        Sample("THE_KEYBOARD_CONDITION_READS_THE_LISTEN_SETTING_AND_THE_PROBE", "KeyboardProbeReadings.current()?.imeWindow ?: false", "true"),
        Sample("THE_KEYBOARD_CONDITION_READS_THE_LISTEN_SETTING_AND_THE_PROBE", "keyboardAllowsListening(root", "keyboardAllowsListenings(root"),
        Sample("TAKE_PATH_PHRASE_SEND_HANDLER_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = voiceListenWhen\n"),
        Sample("TAKE_PATH_PHRASE_SEND_HANDLER_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = AppSettings().voiceListenWhen\n"),
        Sample("TAKE_PATH_PHRASE_WIRING_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = voiceListenWhen\n"),
        Sample("TAKE_PATH_PHRASE_WIRING_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = AppSettings().voiceListenWhen\n"),
        Sample("TAKE_PATH_PHRASE_STREAM_SOURCE_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = voiceListenWhen\n"),
        Sample("TAKE_PATH_PHRASE_STREAM_SOURCE_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = AppSettings().voiceListenWhen\n"),
        Sample("TAKE_PATH_TILE_SPOKEN_SEND_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = voiceListenWhen\n"),
        Sample("TAKE_PATH_TILE_SPOKEN_SEND_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n\nval listenProbe: Any? = AppSettings().voiceListenWhen\n"),
    )

    private val quiet: List<Sample> = listOf(
        Sample("A_WAKE_SHOWS_THE_TILE_BEGINS_A_TAKE_AND_CHECKS_AGAIN", "it.onShake(); it.onBegin(); wake.nudge()", "it.onShake(); it.onBegin(); wake.nudge() /* begin */"),
        Sample("THE_SWITCH_CHECKS_AGAIN_AND_FETCHES_THE_MODEL", "wake.nudge(); if (on) keyword.maybeStart()", "wake.nudge()\n        if (on) keyword.maybeStart()"),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "{ on -> app.tileHost.onWakeSwitchChanged(on) }", "{ on -> app.tileHost.onWakeSwitchChanged(on) } // ADR-056"),
        Sample("THE_SENSITIVITY_RESTARTS_THE_IDLE_RUN", "wake.restart()", "wake.restart() /* level */"),
        Sample("THE_IDLE_MICROPHONE_IS_THE_ROOTS_ONE_SOURCE_AND_FEEDS_ONLY_THE_IDLE_STREAM", "MicCapture(root.micSource,", "MicCapture(root.micSource, // the one source\n       "),
        Sample("THE_SWITCH_THE_TAKE_AND_THE_GATE_ARE_READ_FROM_THE_APP", "    phrase.idleGate = wake\n", "    phrase.idleGate = wake // bound\n"),
        Sample("THE_KEYBOARD_READING_CHECKS_IDLE_LISTENING", "; wake.nudge() }, main)", "; wake.nudge() /* reading */ }, main)"),
        Sample("THE_KEYBOARD_CONDITION_READS_THE_LISTEN_SETTING_AND_THE_PROBE", "keyboardOk = { keyboardAllowsListening(", "keyboardOk = { keyboardAllowsListening( /* idle */"),
        Sample("THE_SETTINGS_SCREEN_TELLS_THE_SWITCH", "onListenWhenChanged = { app.tileHost.wake.nudge() }", "onListenWhenChanged = { app.tileHost.wake.nudge() } /* listen */"),
        Sample("TAKE_PATH_PHRASE_SEND_HANDLER_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n// voiceListenWhen is read in the idle host only\n"),
        Sample("TAKE_PATH_PHRASE_WIRING_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n// voiceListenWhen is read in the idle host only\n"),
        Sample("TAKE_PATH_PHRASE_STREAM_SOURCE_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n// voiceListenWhen is read in the idle host only\n"),
        Sample("TAKE_PATH_TILE_SPOKEN_SEND_NEVER_READS_THE_LISTEN_SETTING", "package dev.breaker.dictation.wiring\n", "package dev.breaker.dictation.wiring\n// voiceListenWhen is read in the idle host only\n"),
    )

    /** The comment-stripped code of [file], with [old] replaced by [new] when given; fails by name when the text is absent. */
    private fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text = AppSourceFiles.mainFile(file)
        if (old == null) return AppSourceFiles.strip(text).code
        val at = text.indexOf(old)
        check(at >= 0) { "app: a wake wiring rule sample lost its text '$old' in $file" }
        return AppSourceFiles.strip(text.substring(0, at) + new + text.substring(at + old.length)).code
    }

    @Test
    fun `every wake wiring rule holds on the real file`() {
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
            assertTrue("app: wake wiring rule ${rule.name} needs at least two firing samples, has $hits", hits >= 2)
            assertTrue("app: wake wiring rule ${rule.name} has no quiet sample", quiet.any { it.rule == rule.name })
        }
    }

    @Test
    fun `every wake wiring rule fires on each of its edited samples`() {
        for (sample in firing) {
            val rule = byName.getValue(sample.rule)
            assertFalse("app: wake wiring rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }

    @Test
    fun `no wake wiring rule fires on a harmless edit`() {
        for (sample in quiet) {
            val rule = byName.getValue(sample.rule)
            assertTrue("app: wake wiring rule ${sample.rule} fired on the harmless edit '${sample.old}' => '${sample.new}'", rule.holds(codeOf(rule.file, sample.old, sample.new)))
        }
    }
}
