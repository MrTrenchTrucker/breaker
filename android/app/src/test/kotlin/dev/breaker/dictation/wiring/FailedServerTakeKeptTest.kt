package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.wiring.ScriptedTranscriptionServer.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No dictation is lost to a server that answers 5xx. In Server mode the recording is kept and offered again on the
 * tile, with and without a phone model, and the phone transcribes nothing. In Auto mode the phone takes over when it
 * has a model. In Local mode the server is never asked and nothing is kept.
 */
internal class FailedServerTakeKeptTest {

    private val switchedOff = Answer(503, """{"error":"transcription is switched off"}""")
    private val broken = Answer(500, """{"error":"internal"}""")
    private val accepted = Answer(202, """{"job_id":"job-1","status":"queued"}""")
    private val done = Answer(200, """{"status":"done","result":{"text":"hello again","language":"en","segments":[]}}""")

    private fun withRig(
        mode: SttMode,
        hasModel: Boolean,
        answers: List<Answer>,
        phoneAnswer: SttResult? = null,
        block: (FailedServerTakeRig, ScriptedTranscriptionServer) -> Unit,
    ) = ScriptedTranscriptionServer(answers).use { server ->
        val rig = if (phoneAnswer == null) FailedServerTakeRig(mode, hasModel, server) else FailedServerTakeRig(mode, hasModel, server, phoneAnswer)
        rig.use { block(it, server) }
    }

    private fun assertOffered(rig: FailedServerTakeRig) {
        assertEquals("app: the tile must offer the recording again", KeptSentences.KEPT, rig.tile.notices.lastOrNull())
        assertEquals("app: the tile must show the failed face", TileState.FAILED, rig.tile.states.last())
        assertEquals("app: the recording must be kept", KeptState.KEPT, rig.keptState)
    }

    /** The server refuses twice and then works: each tap sends the same recording, and the last one is typed. */
    private fun assertServerModeOffersItAgain(refusal: Answer, hasModel: Boolean) =
        withRig(SttMode.SERVER, hasModel, listOf(refusal, refusal, accepted, done)) { rig, server ->
            rig.takeFromTheTile()
            assertEquals("app: the server must have heard the take once", 1, server.uploads.size)
            assertTrue("app: the upload must carry a recording", server.uploads[0].any { it.contains("RIFF") })
            assertOffered(rig)

            rig.tapTheTile()
            assertEquals("app: a tap must send the recording", 2, server.uploads.size)
            assertEquals("app: a tap must send the same recording", server.uploads[0], server.uploads[1])
            assertOffered(rig)

            rig.tapTheTile()
            assertEquals("app: a second tap must send the same recording", listOf(server.uploads[0], server.uploads[0]), server.uploads.drop(1))
            assertEquals("app: the text must be typed once", 1, rig.committer.commits)
            assertEquals("app: the tile must show the sent face", TileState.SENT, rig.tile.states.last())
            assertEquals("app: a sent recording must not stay kept", KeptState.NONE, rig.keptState)
            assertEquals("app: the phone must transcribe nothing in Server mode", 0, rig.phone.calls)
            assertTrue("app: a tap on a kept take must not open the launcher", rig.opener.routes.isEmpty())
        }

    @Test
    fun `server mode with a phone model offers a take again after a 503`() = assertServerModeOffersItAgain(switchedOff, hasModel = true)

    @Test
    fun `server mode with a phone model offers a take again after a 500`() = assertServerModeOffersItAgain(broken, hasModel = true)

    @Test
    fun `server mode with no phone model offers a take again after a 503`() = assertServerModeOffersItAgain(switchedOff, hasModel = false)

    @Test
    fun `server mode with no phone model offers a take again after a 500`() = assertServerModeOffersItAgain(broken, hasModel = false)

    @Test
    fun `auto mode with a phone model lets the phone take over and keeps nothing`() {
        for (refusal in listOf(switchedOff, broken)) {
            withRig(SttMode.AUTO, hasModel = true, answers = listOf(refusal)) { rig, server ->
                rig.takeFromTheTile()
                assertEquals("app: the server is asked once", 1, server.uploads.size)
                assertEquals("app: the phone must take over once", 1, rig.phone.calls)
                assertEquals("app: the phone's text must be typed", 1, rig.committer.commits)
                assertEquals("app: the tile must show the phone fallback face", TileState.SENT_LOCAL, rig.tile.states.last())
                assertEquals("app: nothing is kept when the phone took over", KeptState.NONE, rig.keptState)
                assertTrue("app: nothing is offered again", rig.tile.notices.isEmpty())
            }
        }
    }

    @Test
    fun `auto mode with a phone model that fails too keeps nothing and says the server's reason`() =
        withRig(SttMode.AUTO, hasModel = true, answers = listOf(switchedOff), phoneAnswer = SttResult.failure(SttError.OTHER, STAND_IN_LOCAL_DETAIL)) { rig, _ ->
            rig.takeFromTheTile()
            assertEquals("app: the phone must be tried once", 1, rig.phone.calls)
            assertEquals("app: Auto with a phone model keeps nothing", KeptState.NONE, rig.keptState)
            assertEquals("app: the server's reason must be shown", listOf("The server is not taking work right now."), rig.tile.notices)
        }

    @Test
    fun `auto mode with no phone model offers the take again`() =
        withRig(SttMode.AUTO, hasModel = false, answers = listOf(switchedOff)) { rig, _ ->
            rig.takeFromTheTile()
            assertOffered(rig)
        }

    @Test
    fun `local mode never asks the server and never keeps a failed take`() =
        withRig(SttMode.LOCAL, hasModel = true, answers = emptyList(), phoneAnswer = SttResult.failure(SttError.OTHER, STAND_IN_LOCAL_DETAIL)) { rig, server ->
            rig.takeFromTheTile()
            assertEquals("app: the phone must be asked once", 1, rig.phone.calls)
            assertEquals("app: a Local take must not be kept", KeptState.NONE, rig.keptState)
            assertEquals("app: the phone's reason must be shown", listOf(STAND_IN_LOCAL_DETAIL), rig.tile.notices)
            assertTrue("app: a Local take must never reach the server", server.uploads.isEmpty())
        }
}
