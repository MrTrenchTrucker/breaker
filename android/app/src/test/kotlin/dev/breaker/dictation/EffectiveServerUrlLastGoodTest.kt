package dev.breaker.dictation

import dev.breaker.dictation.core.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A last good address that is not in the stored list is never the effective address.
 *
 * A listed or unlisted stored last good is what [effectiveServerUrl] would start from, so an address the
 * user had removed (or moved out of the list) could answer a request when nothing in the list did.
 * The guard drops it, so the fallback is entry 1. One test per branch: a last good that is listed and
 * nothing answers keeps it, a last good that is not listed falls back to entry 1, and a blank last good
 * falls back to entry 1.
 */
class EffectiveServerUrlLastGoodTest {
    private val home = "https://home.example"
    private val road = "https://road.example"
    private val removed = "https://removed.example"

    private fun nothingAnswers(): (String) -> Boolean = { false }

    @Test
    fun `a listed last good is the fallback when nothing answers`() {
        val settings = AppSettings(serverUrl = home, serverAddresses = listOf(home, road), serverLastGood = road)
        assertEquals(road, effectiveServerUrl(settings, nothingAnswers()))
    }

    @Test
    fun `a last good that is not listed is dropped and entry 1 is the fallback`() {
        val settings = AppSettings(serverUrl = home, serverAddresses = listOf(home, road), serverLastGood = removed)
        assertEquals(home, effectiveServerUrl(settings, nothingAnswers()))
    }

    @Test
    fun `a blank last good falls back to entry 1`() {
        val settings = AppSettings(serverUrl = home, serverAddresses = listOf(home, road), serverLastGood = "")
        assertEquals(home, effectiveServerUrl(settings, nothingAnswers()))
    }

    @Test
    fun `a dropped last good is never asked about, only the list is`() {
        val asked = mutableListOf<String>()
        val settings = AppSettings(serverUrl = home, serverAddresses = listOf(home, road), serverLastGood = removed)
        effectiveServerUrl(settings) { address ->
            asked += address
            false
        }
        assertEquals(listOf(home, road), asked)
    }
}
