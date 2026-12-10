package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the Voice control wiring in the app's own files: the switch reaches the phrase handler through the slot, the
 * tile host sets the switch reader on the slot, and the handler checks the switch both when a take starts its detector
 * and when the detector reports a send. Each rule holds on the real files and is broken by an edited sample.
 */
class VoiceControlWiringGateTest {

    private class Rule(val name: String, val file: String, val pattern: String, val times: Int = 1) {
        fun holds(code: String): Boolean = Regex(pattern).findAll(code).count() == times
    }

    private class Sample(val rule: String, val old: String, val new: String)

    private val slotHandsTheSwitch: String = """\bhandler\s*\.\s*setVoiceControl\s*\{\s*voice\s*\.\s*get\(\)\s*\.\s*invoke\(\)\s*\}"""
    private val tileHostGivesTheSwitch: String =
        """\broot\s*\.\s*phraseSlot\s*\.\s*setVoiceControl\s*\{\s*root\s*\.\s*settingsStore\s*\.\s*load\(\)\s*\.\s*wakeListening\s*\}"""
    private val beginChecksTheSwitch: String ="""\bstop\(\)\s*if\s*\(\s*!\s*voiceOn\(\)\s*\)\s*return\s*try\s*\{"""
    private val reportChecksTheSwitch: String =
        """if\s*\(\s*!\s*voiceOn\(\)\s*\)\s*return\s*if\s*\(\s*current\s*\.\s*get\(\)\s*!==\s*run\s*\)"""

    private val rules: List<Rule> = listOf(
        Rule("SLOT_HANDS_THE_SWITCH_TO_THE_HANDLER", "wiring/PhraseWiring.kt", slotHandsTheSwitch),
        Rule("TILE_HOST_GIVES_THE_SLOT_THE_SWITCH", "host/TileHost.kt", tileHostGivesTheSwitch),
        Rule("BEGUN_BUILDS_NO_DETECTOR_WHEN_OFF", "wiring/PhraseSendHandler.kt", beginChecksTheSwitch),
        Rule("A_REPORTED_SEND_IS_IGNORED_WHEN_OFF", "wiring/PhraseSendHandler.kt", reportChecksTheSwitch),
    )

    private val samples: List<Sample> = listOf(
        Sample("SLOT_HANDS_THE_SWITCH_TO_THE_HANDLER", "handler.setVoiceControl { voice.get().invoke() }", "handler.setVoiceControl { true }"),
        Sample("TILE_HOST_GIVES_THE_SLOT_THE_SWITCH", "root.phraseSlot.setVoiceControl { root.settingsStore.load().wakeListening }", "root.phraseSlot.setVoiceControl { true }"),
        Sample("BEGUN_BUILDS_NO_DETECTOR_WHEN_OFF", "if (!voiceOn()) return\n        try {", "try {"),
        Sample("A_REPORTED_SEND_IS_IGNORED_WHEN_OFF", "if (!voiceOn()) return\n        if (current.get() !== run) return", "if (current.get() !== run) return"),
    )

    /** The main file [file] below the package folder, with comments and literal text removed; [old] replaced by [new] first. */
    private fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/" + file)
        val changed: String = if (old == null) text else edit(text, old, new)
        return AppSourceFiles.strip(changed).code
    }

    /** [old] replaced by [new]; [old] must occur exactly once, so a sample cannot go quiet by a typo or hit two places. */
    private fun edit(text: String, old: String, new: String): String {
        val first: Int = text.indexOf(old)
        check(first >= 0) { "app: a voice control sample lost its text '$old'" }
        check(first == text.lastIndexOf(old)) { "app: a voice control sample occurs twice: '$old'" }
        return text.replace(old, new)
    }

    @Test
    fun `the voice control wiring holds on the real files`() {
        for (rule in rules) {
            assertTrue("app: ${rule.file} breaks the voice control rule ${rule.name}", rule.holds(codeOf(rule.file)))
        }
    }

    /**
     * The order of the tile host: its init block runs at construction, so the slot's reader is set before any take
     * can reach the handler. The lazy handler is first bound only from a method of the host, which is called after
     * construction. A text pin: TileHost cannot be built on the JVM.
     */
    private fun tileHostSetsTheSwitchAtConstruction(code: String): Boolean {
        val open: Int = Regex("""\binit\s*\{""").find(code)?.range?.last ?: return false
        var depth = 0
        var close = -1
        for (i in open until code.length) {
            if (code[i] == '{') depth++
            if (code[i] == '}') depth--
            if (depth == 0) {
                close = i
                break
            }
        }
        if (close < 0) return false
        val set: Int = Regex(tileHostGivesTheSwitch).find(code)?.range?.first ?: return false
        return set > open && set < close
    }

    private val tileHostLine: String = "        root.phraseSlot.setVoiceControl { root.settingsStore.load().wakeListening }\n"

    @Test
    fun `the tile host sets the slot reader in its init block, at construction`() {
        assertTrue(
            "app: host/TileHost.kt does not set the slot's Voice control reader in its init block",
            tileHostSetsTheSwitchAtConstruction(codeOf("host/TileHost.kt")),
        )
    }

    @Test
    fun `an edited tile host that drops or moves the slot reader out of init breaks the order`() {
        val text: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/host/TileHost.kt")
        val dropped: String = AppSourceFiles.strip(edit(text, tileHostLine, "")).code
        assertFalse(
            "app: the order rule must break when the tile host drops the slot reader",
            tileHostSetsTheSwitchAtConstruction(dropped),
        )
        val moved: String = edit(
            edit(text, tileHostLine, ""),
            "    fun addHomeLevelSink(sink: LevelSink) {",
            "    private fun wireVoice() {\n" + tileHostLine + "    }\n\n    fun addHomeLevelSink(sink: LevelSink) {",
        )
        assertFalse(
            "app: the order rule must break when the tile host moves the slot reader out of init",
            tileHostSetsTheSwitchAtConstruction(AppSourceFiles.strip(moved).code),
        )
    }

    @Test
    fun `each edited voice control sample breaks the rule it names`() {
        val byName: Map<String, Rule> = rules.associateBy { it.name }
        for (sample in samples) {
            val rule: Rule = byName.getValue(sample.rule)
            assertFalse(
                "app: the voice control rule ${sample.rule} must break on '${sample.old}' => '${sample.new}'",
                rule.holds(codeOf(rule.file, sample.old, sample.new)),
            )
        }
    }
}
