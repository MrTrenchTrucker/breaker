package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.port.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A delegate that overrides recordNoticesShown itself and counts the calls, and counts the saves.
 * The override is what the wrapper must reach, not the interface default.
 */
private class ForwardingDelegate : SettingsStore {
    var current: AppSettings = AppSettings()
    val noticeCalls = mutableListOf<Pair<Long, Long>>()
    var saveCount = 0

    override fun load(): AppSettings = current

    override fun save(settings: AppSettings) {
        saveCount++
        current = settings
    }

    override fun recordNoticesShown(resetMillis: Long, keysMillis: Long) {
        noticeCalls.add(resetMillis to keysMillis)
    }
}

class ProbeRefreshingNoticesForwardTest {

    @Test
    fun `recordNoticesShown reaches the delegate's own override exactly once with both dates`() {
        val delegate = ForwardingDelegate()
        val store = ProbeRefreshingSettingsStore(delegate) {}

        store.recordNoticesShown(1L, 2L)

        assertEquals("the delegate's override must run once with the two dates", listOf(1L to 2L), delegate.noticeCalls)
    }

    @Test
    fun `recordNoticesShown does not save through the delegate`() {
        val delegate = ForwardingDelegate()
        val store = ProbeRefreshingSettingsStore(delegate) {}

        store.recordNoticesShown(1L, 2L)

        assertEquals("the delegate's save must not be called for a notice record", 0, delegate.saveCount)
    }

    @Test
    fun `recordNoticesShown does not call the address refresh`() {
        val delegate = ForwardingDelegate()
        var callbackCount = 0
        val store = ProbeRefreshingSettingsStore(delegate) { callbackCount++ }

        store.recordNoticesShown(1L, 2L)

        assertEquals("the address refresh must not run for a notice record", 0, callbackCount)
    }
}
