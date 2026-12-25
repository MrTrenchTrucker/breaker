package dev.breaker.dictation.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/*
 * The three calls for the voice phrases' download have default bodies, so a view with no row for the phrases compiles
 * without them, and the calls do nothing to it.
 */
class DownloadControlDefaultsTest {
    /** Overrides only the calls that have no default, and counts the ones it is asked for. */
    private class Bare : DownloadControl {
        var refreshes = 0
        var focuses = 0

        override fun refresh() {
            refreshes++
        }

        override fun focusDownload(): Boolean {
            focuses++
            return false
        }
    }

    /** Draws the speech model's download only, and keeps every call it gets for it. */
    private class SpeechOnly : DownloadControl {
        val calls = mutableListOf<String>()

        override fun refresh() {}

        override fun focusDownload(): Boolean = false

        override fun downloadProgress(doneMb: Int, totalMb: Int) {
            calls.add("progress $doneMb of $totalMb")
        }

        override fun downloadChecking() {
            calls.add("checking")
        }

        override fun downloadStopped() {
            calls.add("stopped")
        }
    }

    private fun reportPhrases(control: DownloadControl) {
        control.phrasesProgress(0, 0)
        control.phrasesProgress(5, 18)
        control.phrasesChecking()
        control.phrasesStopped()
    }

    @Test
    fun `the three phrase calls do nothing on a view that does not override them`() {
        val control = Bare()
        reportPhrases(control)
        assertEquals("the redraws the phrase calls caused", 0, control.refreshes)
        assertEquals("the focus calls the phrase calls caused", 0, control.focuses)
    }

    @Test
    fun `a phrase call never reaches the speech model's download`() {
        val control = SpeechOnly()
        reportPhrases(control)
        assertEquals(emptyList<String>(), control.calls)
        control.downloadProgress(12, 365)
        assertEquals("the speech model's own call", listOf("progress 12 of 365"), control.calls)
    }
}
