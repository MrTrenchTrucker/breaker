package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The automatic keyword download runs only while Voice control is on. The switch is read each time a start is
 * asked for; a reading that throws counts as off; a start that throws does not reach the caller.
 */
internal class KeywordAutoDownloadOffSwitchTest {

    private var on = true
    private var onThrows = false
    private var starts = 0
    private var startThrows = false

    private fun trigger() = whenVoiceControlOn(
        { if (onThrows) throw IllegalStateException("no reading") else on },
    ) {
        starts += 1
        if (startThrows) throw IllegalStateException("start failed")
    }

    @Test
    fun `with the switch on the start runs`() {
        trigger()
        assertEquals("app: one start", 1, starts)
    }

    @Test
    fun `with the switch off nothing starts`() {
        on = false
        trigger()
        assertEquals("app: Voice control off means no download", 0, starts)
    }

    @Test
    fun `a switch reading that throws counts as off`() {
        onThrows = true
        trigger()
        assertEquals("app: an unreadable switch starts nothing", 0, starts)
    }

    @Test
    fun `the switch is read at each trigger`() {
        on = false
        trigger()
        on = true
        trigger()
        on = false
        trigger()
        assertEquals("app: only the trigger made while the switch was on started", 1, starts)
    }

    @Test
    fun `a start that throws does not reach the caller`() {
        startThrows = true
        trigger()
        assertEquals("app: the start ran once and its failure stayed inside", 1, starts)
    }
}
