package dev.breaker.dictation.wiring

import dev.breaker.dictation.ui.HomeControl
import dev.breaker.shared.api.ServiceStatus
import dev.breaker.shared.api.ServiceStatusReply
import org.junit.Assert.assertEquals
import org.junit.Test

/** The way of a status body from its bytes to the line on Home, for the speech service and for a name the app does not know. */
class ServiceStatusNewNameTest {

    /** A Home that keeps the line, so the words are the ui module's own. */
    private class LineHome : HomeControl {
        var line: String? = null

        override fun showLine(line: String?) {
            this.line = line
        }

        override fun showRecording(recording: Boolean) {}

        override fun refresh() {}
    }

    private fun bodyWith(entry: String): String =
        """{"services":[{"name":"sync-api","up":true},{"name":"whisper-server","up":true},$entry]}"""

    private fun replyOf(entry: String): ServiceStatusReply =
        checkNotNull(ServiceStatusJson.decode(bodyWith(entry).toByteArray(Charsets.UTF_8))) { "app: the status body does not parse" }

    private fun lineFor(entry: String): String? {
        val asker = FakeAsker()
        asker.answers.add(ServiceStatusAnswer.Answered(replyOf(entry)))
        val post = FakeDelayedPost()
        val home = LineHome()
        ServiceStatusHome(asker, { true }, InlineBackground, StatusInlineMain, post, statusClock(post)).onResume(home)
        return home.line
    }

    @Test
    fun `an entry with a reason reads as a name and up or down`() =
        assertEquals(
            ServiceStatusReply(listOf(ServiceStatus("sync-api", true), ServiceStatus("whisper-server", true), ServiceStatus("speech-service", false))),
            replyOf("""{"name":"speech-service","up":false,"reason":"switched_off"}"""),
        )

    @Test
    fun `the speech service down says that transcription is down`() {
        for (reason in listOf("not_reachable", "key_refused", "switched_off", "setting_unknown")) {
            assertEquals("app: the reason $reason", "Transcription is down.", lineFor("""{"name":"speech-service","up":false,"reason":"$reason"}"""))
        }
    }

    @Test
    fun `the speech service up leaves the all-up line`() =
        assertEquals("All services are up.", lineFor("""{"name":"speech-service","up":true}"""))

    @Test
    fun `an unknown part that is down is named, and its name is not trusted`() {
        assertEquals("training is down.", lineFor("""{"name":"training","up":false}"""))
        assertEquals("A part of the server is down.", lineFor("""{"name":"training\nAll is well","up":false}"""))
    }
}
