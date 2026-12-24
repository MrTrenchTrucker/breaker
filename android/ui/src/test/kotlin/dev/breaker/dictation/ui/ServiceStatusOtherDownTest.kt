package dev.breaker.dictation.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The status line when something other than the two first services is down. The words are written out here, so a
 * change of a sentence is seen. A name comes from the server, so only a short plain name is drawn.
 */
class ServiceStatusOtherDownTest {

    private fun line(vararg services: Pair<String, Boolean>): String? =
        serviceStatusLine(services.toList(), failed = false, asked = true)

    private fun lineWithDown(name: String): String? = line("sync-api" to true, "whisper-server" to true, name to false)

    @Test
    fun `the speech service down says that transcription is down`() =
        assertEquals("Transcription is down.", lineWithDown("speech-service"))

    @Test
    fun `an unknown name that is down is named`() {
        for (name in listOf("training", "Training-2", "x", "9", "a".repeat(40))) {
            assertEquals("ui: the line must name $name", "$name is down.", lineWithDown(name))
        }
    }

    @Test
    fun `an unknown name that is up changes nothing`() {
        assertEquals("All services are up.", line("sync-api" to true, "whisper-server" to true, "training" to true))
        assertEquals("Transcription is down.", line("sync-api" to true, "whisper-server" to false, "training" to true))
    }

    @Test
    fun `a name that may not be shown gets the line without a name`() {
        val refused = listOf(
            "", " ", "a b", "training.", "training\n", "training\r\nAll is well", "a_b", "a/b", "http://x.test/", "<b>x</b>",
            "caf\u00e9", "\u0430pi", "\u202etraining", "\uff11", "a".repeat(41),
        )
        for (name in refused) {
            val codes = name.map { it.code }
            assertEquals("ui: the name with the codes $codes must not be shown", "A part of the server is down.", lineWithDown(name))
        }
    }

    @Test
    fun `with several down the worst one is said, in any order`() {
        val all = listOf("training" to false, "speech-service" to false, "sync-api" to false)
        assertEquals("Server not reachable.", line(*all.toTypedArray()))
        assertEquals("Server not reachable.", line(*all.reversed().toTypedArray()))
        assertEquals("Transcription is down.", line("training" to false, "speech-service" to false, "sync-api" to true))
        assertEquals("Transcription is down.", line("sync-api" to true, "whisper-server" to false, "training" to false))
    }

    @Test
    fun `with several unknown ones down the first name that may be shown is said`() {
        assertEquals("training is down.", line("sync-api" to true, "training" to false, "backup" to false))
        assertEquals("backup is down.", line("sync-api" to true, "a b" to false, "backup" to false))
        assertEquals("backup is down.", line("training" to true, "a b" to true, "backup" to false))
    }
}
