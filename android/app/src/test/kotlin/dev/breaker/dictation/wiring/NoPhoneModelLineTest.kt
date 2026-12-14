package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the failure line of a take that has no phone model to fall back on (issue #718): in Auto mode with
 * no phone model, a failed take says so; with a model, or outside Auto, the line is the one given today.
 */
internal class NoPhoneModelLineTest {

    @Test
    fun `with a phone model the line is the detail as today`() {
        assertEquals("The server is busy.", failureLine("The server is busy.", SttError.SERVER_UNREACHABLE, noPhoneModel = false))
        assertEquals(RunnerSentences.NOTHING_HEARD, failureLine(null, SttError.OTHER, noPhoneModel = false))
    }

    @Test
    fun `a server failure with no phone model adds the hint`() {
        assertEquals(
            "app: the hint must follow the server's reason",
            "The server key is not set. " + ModelSentences.NO_PHONE_MODEL_HINT,
            failureLine("The server key is not set.", SttError.OTHER, noPhoneModel = true),
        )
    }

    @Test
    fun `the phone's own no-model answer is replaced, not doubled`() {
        assertEquals(
            "app: Auto with the server down and no model must say both in one sentence",
            ModelSentences.SERVER_AND_PHONE_OUT,
            failureLine("No model installed for 'small'.", SttError.LOCAL_MODEL_MISSING, noPhoneModel = true),
        )
    }

    @Test
    fun `nothing heard gets no hint`() {
        assertEquals(RunnerSentences.NOTHING_HEARD, failureLine(null, SttError.OTHER, noPhoneModel = true))
    }

    @Test
    fun `the new sentences are short plain ASCII and end like sentences`() {
        for (s in listOf(ModelSentences.NO_PHONE_MODEL_HINT, ModelSentences.SERVER_AND_PHONE_OUT, ModelSentences.NO_SERVER_ADDRESS)) {
            assertTrue("app: '$s' is over 63 characters", s.length <= 63)
            assertTrue("app: '$s' is not ASCII", s.all { it.code in 32..126 })
            assertTrue("app: '$s' must end with a full stop", s.endsWith("."))
        }
        assertEquals("There is no phone model to take over.", ModelSentences.NO_PHONE_MODEL_HINT)
        assertEquals("The server is out of reach and there is no phone model.", ModelSentences.SERVER_AND_PHONE_OUT)
        assertEquals("Set your server address in Breaker first.", ModelSentences.NO_SERVER_ADDRESS)
    }

    @Test
    fun `the runner maps a failed take through the failure line with its hint provider`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/DictationRunner.kt")).code
        assertTrue("app: the runner must map a failure through failureLine", Regex("""FinishResult\.Failed\(\s*failureLine\(\s*result\.detail\s*,\s*result\.error\s*,""").containsMatchIn(code))
        val host = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/host/TileHost.kt")).code
        val component = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/DictationComponent.kt")).code
        assertTrue("app: the component must hand the hint to the runner", Regex("""\bbuilt\.noPhoneModel\.set\(\s*noPhoneModel\s*\)""").containsMatchIn(component))
        assertTrue("app: the tile host must give the root the no-phone-model hint", Regex("""root\.noPhoneModelHint\s*=\s*\{\s*recordReady\.noPhoneModelInAuto\(\)\s*\}""").containsMatchIn(host))
    }
}
