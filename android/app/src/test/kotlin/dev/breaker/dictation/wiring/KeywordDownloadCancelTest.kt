package dev.breaker.dictation.wiring

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keyword fetch stops when the phone's network turns metered while it runs (the fetcher keeps the partial
 * file, so the next unmetered trigger resumes it). The stop signal is the metered reading itself; a reading that
 * throws counts as metered.
 */
internal class KeywordDownloadCancelTest {

    @Test
    fun `an unmetered network does not stop the fetch`() {
        assertFalse("app: unmetered means keep fetching", cancelOnMetered { false }.invoke())
    }

    @Test
    fun `a metered network stops the fetch`() {
        assertTrue("app: mobile data means stop", cancelOnMetered { true }.invoke())
    }

    @Test
    fun `a reading that throws stops the fetch`() {
        assertTrue("app: no reading counts as metered", cancelOnMetered { throw IllegalStateException("no reading") }.invoke())
    }

    @Test
    fun `the stop signal follows the network as it changes`() {
        var metered = false
        val stop = cancelOnMetered { metered }
        assertFalse("app: unmetered at the start", stop())
        metered = true
        assertTrue("app: the network moved to mobile data midway", stop())
        metered = false
        assertFalse("app: back on an unmetered network, the next fetch is not stopped", stop())
    }
}
