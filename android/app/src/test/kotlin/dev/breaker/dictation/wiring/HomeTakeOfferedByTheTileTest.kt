package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSourceException.Reason
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.gates.AppSourceFiles
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.wiring.ScriptedTranscriptionServer.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A take that fails on Home has no control of its own there. The tile offers its recording, and Home says so only
 * while the recording is kept and the tile is on the screen and idle: a tap must never meet an empty slot.
 */
internal class HomeTakeOfferedByTheTileTest {

    private val switchedOff = Answer(503, """{"error":"transcription is switched off"}""")
    private val accepted = Answer(202, """{"job_id":"job-1","status":"queued"}""")
    private val done = Answer(200, """{"status":"done","result":{"text":"hello again","language":"en","segments":[]}}""")
    private val reason = "The server is not taking work right now."

    private fun withRig(answers: List<Answer>, mode: SttMode = SttMode.SERVER, block: (FailedServerTakeRig, ScriptedTranscriptionServer) -> Unit) =
        ScriptedTranscriptionServer(answers).use { server ->
            FailedServerTakeRig(mode, hasModel = true, server = server).use { block(it, server) }
        }

    private fun assertHome(rig: FailedServerTakeRig, line: String?, namesTheTile: Boolean, whenItIs: String) =
        assertEquals("app: Home $whenItIs", DrawnHome.Drawing(line, namesTheTile), rig.home.shown)

    /** Home shows the reason alone, and the tile shows no failure and says nothing. */
    private fun assertNotOffered(rig: FailedServerTakeRig) {
        assertHome(rig, reason, namesTheTile = false, whenItIs = "with no tile on the screen")
        assertTrue("app: the tile must not say anything", rig.tile.notices.isEmpty())
        assertTrue("app: the tile must not show a failure", TileState.FAILED !in rig.tile.states)
    }

    @Test
    fun `with the tile on the screen the tile offers the take and home says where to tap`() =
        withRig(listOf(switchedOff, accepted, done)) { rig, server ->
            rig.showTheTile()
            rig.takeFromHome()
            assertHome(rig, reason, namesTheTile = true, whenItIs = "while the tile offers the take")
            assertEquals("app: the tile must offer the recording", listOf(KeptSentences.KEPT), rig.tile.notices)
            assertEquals("app: the tile must show the failed face", TileState.FAILED, rig.tile.states.last())

            rig.tapTheTile()
            assertEquals("app: a tap must send the recording of Home", listOf(server.uploads[0], server.uploads[0]), server.uploads)
            assertTrue("app: the upload must carry a recording", server.uploads[0].any { it.contains("RIFF") })
            assertEquals("app: the text must go where a take of the tile goes", 1, rig.committer.commits)
            assertEquals("app: the tile must show the sent face", TileState.SENT, rig.tile.states.last())
            assertEquals("app: a sent recording must not stay kept", KeptState.NONE, rig.keptState)
            assertEquals("app: the phone must transcribe nothing in Server mode", 0, rig.phone.calls)
        }

    @Test
    fun `with the tile closed by the user home shows the reason alone`() = withRig(listOf(switchedOff)) { rig, _ ->
        rig.showTheTile()
        rig.closeTheTile()
        rig.takeFromHome()
        assertNotOffered(rig)
    }

    @Test
    fun `with a tile the phone does not allow home shows the reason alone`() = withRig(listOf(switchedOff)) { rig, _ ->
        rig.tile.showResult = TileShow.NO_PERMISSION
        rig.showTheTile()
        rig.takeFromHome()
        assertNotOffered(rig)
    }

    @Test
    fun `a home take that works offers nothing`() = withRig(listOf(accepted, done)) { rig, _ ->
        rig.showTheTile()
        rig.takeFromHome()
        assertHome(rig, EndingTexts.SAVED_AND_COPIED, namesTheTile = false, whenItIs = "after a take that worked")
        assertTrue("app: the tile must not say anything", rig.tile.notices.isEmpty())
        assertTrue("app: the tile must not show a failure", TileState.FAILED !in rig.tile.states)
    }

    @Test
    fun `a failed take that is not kept is not offered`() = withRig(emptyList(), mode = SttMode.LOCAL) { rig, server ->
        rig.phone.result = SttResult.failure(SttError.OTHER, STAND_IN_LOCAL_DETAIL)
        rig.showTheTile()
        rig.takeFromHome()
        assertHome(rig, STAND_IN_LOCAL_DETAIL, namesTheTile = false, whenItIs = "after a take that is not kept")
        assertTrue("app: the tile must not say anything", rig.tile.notices.isEmpty())
        assertTrue("app: a Local take must never reach the server", server.uploads.isEmpty())
    }

    @Test
    fun `a new take on home takes the offer off the tile`() = withRig(listOf(switchedOff)) { rig, server ->
        rig.showTheTile()
        rig.takeFromHome()
        assertEquals("app: the tile must show the failed face", TileState.FAILED, rig.tile.states.last())
        rig.beginOnHome()
        assertEquals("app: a new take must wipe the kept one", KeptState.NONE, rig.keptState)
        assertEquals("app: the tile must not offer a wiped take", TileState.ARMED, rig.tile.states.last())
        assertHome(rig, null, namesTheTile = false, whenItIs = "during a new take")
        assertEquals("app: nothing is sent by a begin", 1, server.uploads.size)
    }

    @Test
    fun `once the recording is sent the way to the tile is gone and the reason is there`() =
        withRig(listOf(switchedOff, accepted, done)) { rig, _ ->
            rig.showTheTile()
            rig.takeFromHome()
            assertHome(rig, reason, namesTheTile = true, whenItIs = "while the tile offers the take")
            rig.tapTheTile()
            assertEquals("app: the recording must be sent", KeptState.NONE, rig.keptState)
            assertHome(rig, reason, namesTheTile = false, whenItIs = "after the recording is sent")
        }

    @Test
    fun `a second refusal brings the way to the tile back`() = withRig(listOf(switchedOff, switchedOff)) { rig, _ ->
        rig.showTheTile()
        rig.takeFromHome()
        rig.tapTheTile()
        assertEquals("app: a refused recording must stay kept", KeptState.KEPT, rig.keptState)
        assertHome(rig, reason, namesTheTile = true, whenItIs = "after a second refusal")
    }

    @Test
    fun `once the recording is wiped by a switch-off the way to the tile is gone and the reason is there`() =
        withRig(listOf(switchedOff)) { rig, _ ->
            rig.showTheTile()
            rig.takeFromHome()
            rig.switchOff()
            assertEquals("app: a switch-off must wipe the recording", KeptState.NONE, rig.keptState)
            assertHome(rig, reason, namesTheTile = false, whenItIs = "after a switch-off")
        }

    @Test
    fun `once the recording is too old the next drawing is without the way to the tile`() =
        withRig(listOf(switchedOff)) { rig, _ ->
            rig.showTheTile()
            rig.takeFromHome()
            rig.pass(KeptTake.MAX_AGE_MS)
            rig.home.refresh()
            assertHome(rig, reason, namesTheTile = true, whenItIs = "at five minutes")
            rig.pass(1L)
            rig.home.refresh()
            assertHome(rig, reason, namesTheTile = false, whenItIs = "at the first drawing after five minutes")
            assertEquals("app: after five minutes the recording must be gone", KeptState.NONE, rig.keptState)
        }

    @Test
    fun `a tile that is closed later takes the way to it along`() = withRig(listOf(switchedOff)) { rig, _ ->
        rig.showTheTile()
        rig.takeFromHome()
        rig.closeTheTile()
        assertEquals("app: a closed tile must not wipe the recording", KeptState.KEPT, rig.keptState)
        assertHome(rig, reason, namesTheTile = false, whenItIs = "after the tile is closed")
    }

    @Test
    fun `a home take is offered although the launcher came to the front while it was recorded`() =
        withRig(listOf(switchedOff, accepted, done)) { rig, _ ->
            rig.showTheTile()
            rig.beginOnHome()
            rig.showTheTile()
            assertEquals("app: the tile must show the take of Home", TileState.RECORDING, rig.tile.states.last())
            rig.endOnHome()
            assertHome(rig, reason, namesTheTile = true, whenItIs = "after the take")
            assertEquals("app: the tile must show the failed face", TileState.FAILED, rig.tile.states.last())
            rig.tapTheTile()
            assertEquals("app: a tap must send the recording", 1, rig.committer.commits)
        }

    /** The slot is wiped before the microphone opens, so a begin that finds none leaves nothing to offer either. */
    private fun assertWithdrawnWithoutAMicrophone(why: Reason, line: String) = withRig(listOf(switchedOff)) { rig, _ ->
        rig.showTheTile()
        rig.takeFromHome()
        rig.tapHomeWithoutAMicrophone(why)
        assertEquals("app: the begin must wipe the kept take", KeptState.NONE, rig.keptState)
        assertHome(rig, line, namesTheTile = false, whenItIs = "after a begin without a microphone")
        rig.microphoneIsFree()
        assertEquals("app: the tile must not offer a wiped take", TileState.ARMED, rig.tile.states.last())
    }

    @Test
    fun `a home begin that fails takes the offer off the tile`() =
        assertWithdrawnWithoutAMicrophone(Reason.DEVICE_FAILED, RunnerSentences.COULD_NOT_RECORD)

    @Test
    fun `a home begin that finds the microphone taken takes the offer off the tile`() =
        assertWithdrawnWithoutAMicrophone(Reason.MICROPHONE_TAKEN, HomeSentences.MIC_TAKEN)

    /** The app joins the parts with these lines, and no test above runs them. */
    @Test
    fun `home is joined to the tile in the app`() {
        fun code(file: String): String = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/$file")).code
        fun once(file: String, pattern: String) = assertEquals("app: $file must hold $pattern once", 1, Regex(pattern).findAll(code(file)).count())
        once("host/TileHost.kt", """\bval\s+keptOffer\s*:\s*KeptOffer\s*=\s*KeptOffer\s*\{\s*toCoordinator\s*\(\s*it\s*\)\s*\}""")
        once("SettingsLauncherActivity.kt", """\bkeptOffer\s*=\s*app\s*\.\s*tileHost\s*\.\s*keptOffer\b""")
        once("wiring/HomeTakeWiring.kt", """\bkeptOffer\s*=\s*keptOffer\s*,""")
    }
}
