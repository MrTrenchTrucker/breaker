package dev.breaker.dictation.wiring

import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The state of the voice phrases from its four readings: which reading wins, what a broken reading counts as, and
 * the size the Settings row names, which comes from the registry.
 */
internal class PhraseStateTest {

    private val broken: () -> Boolean = { throw IllegalStateException("no reading") }

    private fun state(
        installed: () -> Boolean = { false },
        trained: () -> Boolean = { false },
        downloading: () -> Boolean = { false },
        metered: () -> Boolean = { false },
    ): Int = phraseStateOf(installed, trained, downloading, metered)

    @Test
    fun `the shipped model makes the phrases ready, also on mobile data and while a download runs`() {
        assertEquals("app: installed is ready", DownloadControl.PHRASES_READY, state(installed = { true }))
        assertEquals("app: installed wins over the network", DownloadControl.PHRASES_READY, state(installed = { true }, metered = { true }))
        assertEquals("app: installed wins over a download", DownloadControl.PHRASES_READY, state(installed = { true }, downloading = { true }))
    }

    @Test
    fun `a trained model counts as ready without the shipped one`() {
        assertEquals("app: trained is ready", DownloadControl.PHRASES_READY, state(trained = { true }, metered = { true }))
    }

    @Test
    fun `a running download shows before the network is asked about`() {
        assertEquals("app: downloading on mobile data", DownloadControl.PHRASES_DOWNLOADING, state(downloading = { true }, metered = { true }))
        assertEquals("app: downloading elsewhere", DownloadControl.PHRASES_DOWNLOADING, state(downloading = { true }))
    }

    @Test
    fun `missing phrases are asked for on a metered network and only named as missing on another`() {
        assertEquals("app: a metered network asks", DownloadControl.PHRASES_ASK, state(metered = { true }))
        assertEquals("app: another network says missing", DownloadControl.PHRASES_MISSING, state())
    }

    @Test
    fun `a network reading that throws counts as metered`() {
        assertEquals("app: no network reading must ask", DownloadControl.PHRASES_ASK, state(metered = broken))
    }

    @Test
    fun `a model reading that throws counts as not installed and a download reading that throws as none`() {
        assertEquals("app: no store reading is missing", DownloadControl.PHRASES_MISSING, state(installed = broken))
        assertEquals("app: no trained reading is missing", DownloadControl.PHRASES_MISSING, state(trained = broken))
        assertEquals("app: a broken store reading does not hide a trained model", DownloadControl.PHRASES_READY, state(installed = broken, trained = { true }))
        assertEquals("app: no download reading is missing", DownloadControl.PHRASES_MISSING, state(downloading = broken))
    }

    @Test
    fun `the size is the registry's keyword entry in the megabytes the phone shows`() {
        assertEquals("app: the size of the keyword entry", ModelSentences.mibToMb(ModelRegistry.KWS_GIGASPEECH_3M.sizeMb), phraseSizeMb())
        assertEquals("app: about 18 MB", 18, phraseSizeMb())
    }
}
