package dev.breaker.dictation.wiring

import dev.breaker.dictation.EffectiveAddress
import dev.breaker.dictation.core.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The address the Home server row is handed, read from a settings store that holds an address.
 *
 * The row's value is the composition root's `serverUrl`, which is the [EffectiveAddress] reader over
 * the store. These tests give that reader a fake store, so the value the Home view receives comes from
 * the stored settings and not from a constant. The row's drawing itself runs on the device view and has
 * no JVM test here; the tree-level rows are pinned in the ui module's home screen test.
 */
class HomeServerAddressWiringTest {

    private val home = "https://breaker.example.test:8443"
    private val second = "https://second.example.test:8443"

    @Test
    fun `the home address is the stored address`() {
        val store = FakeSettingsStore(AppSettings(serverUrl = home, serverAddresses = listOf(home)))
        assertEquals(home, EffectiveAddress(store, fixedClock).serverUrl())
    }

    @Test
    fun `the home address is the first stored address when no address has answered`() {
        val store = FakeSettingsStore(AppSettings(serverUrl = home, serverAddresses = listOf(home, second)))
        assertEquals(home, EffectiveAddress(store, fixedClock).serverUrl())
    }

    @Test
    fun `the home address is blank when no address is stored`() {
        assertEquals("", EffectiveAddress(FakeSettingsStore(AppSettings()), fixedClock).serverUrl())
    }

    @Test
    fun `the home address follows an edit to the store`() {
        val store = FakeSettingsStore(AppSettings(serverUrl = home, serverAddresses = listOf(home)))
        val address = EffectiveAddress(store, fixedClock)
        assertEquals(home, address.serverUrl())
        store.current = AppSettings(serverUrl = second, serverAddresses = listOf(second))
        assertEquals(second, address.serverUrl())
    }
}
