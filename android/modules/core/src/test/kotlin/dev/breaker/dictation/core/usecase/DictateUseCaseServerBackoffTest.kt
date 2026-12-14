package dev.breaker.dictation.core.usecase

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AudioFormat
import dev.breaker.dictation.core.model.DictationResult
import dev.breaker.dictation.core.model.DictationSession
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.port.ConnectivityProbe
import dev.breaker.dictation.core.testing.FakeWavEncoder
import dev.breaker.dictation.core.testing.FixedClock
import dev.breaker.dictation.core.testing.InMemorySettingsStore
import dev.breaker.dictation.core.testing.PassThroughFormatter
import dev.breaker.dictation.core.testing.RecordingSttEngine
import dev.breaker.dictation.core.testing.ScriptedConnectivityProbe
import dev.breaker.dictation.core.testing.SequentialIds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto mode after the server fails: the phone takes over, and the server is skipped for
 * five minutes after each failure. After three failures in a row, Auto stops choosing the
 * server until the user picks Server or Local mode, or changes the server address list.
 * A success resets the count. The count is kept in memory only.
 */
class DictateUseCaseServerBackoffTest {
    private val oneSecond = FloatArray(AudioFormat.SAMPLE_RATE_HZ) { 0.1f }

    private val clock = FixedClock()
    private val settingsStore = InMemorySettingsStore(
        AppSettings(mode = SttMode.AUTO, serverUrl = "address-one", serverAddresses = listOf("address-one"), formattingEnabled = false),
    )
    private val probe = ScriptedConnectivityProbe(reachable = true)
    /** When true, the phone answers that no model is installed. When false, it answers "phone words". */
    private var phoneHasNoModel = false

    private val phone = RecordingSttEngine("phone") {
        if (phoneHasNoModel) SttResult.failure(SttError.LOCAL_MODEL_MISSING, "No model installed.") else SttResult.Success(text = "phone words")
    }

    /** When true, the server answers a failure. When false, it answers a success. */
    private var serverFails = true

    /** When true, the next server call sets the interrupt flag and answers a failure. */
    private var interruptNext = false

    private val server = RecordingSttEngine("server") {
        if (interruptNext) {
            Thread.currentThread().interrupt()
            SttResult.failure(SttError.OTHER, "interrupted")
        } else if (serverFails) {
            SttResult.failure(SttError.OTHER, "server down")
        } else {
            SttResult.Success(text = "server words")
        }
    }

    /** The use case under test. A non-null [cap] is passed as the phone cap (remainingPhoneMs). */
    private fun backoffUseCase(connectivity: ConnectivityProbe = probe, cap: (() -> Long?)? = null): DictateUseCase {
        if (cap != null) {
            return DictateUseCase(
                settings = settingsStore,
                probe = connectivity,
                localEngine = phone,
                serverEngine = server,
                serverFormatter = PassThroughFormatter,
                wavEncoder = FakeWavEncoder,
                clock = clock,
                ids = SequentialIds(),
                localFormatter = PassThroughFormatter,
                remainingPhoneMs = cap,
            )
        }
        return DictateUseCase(
            settings = settingsStore,
            probe = connectivity,
            localEngine = phone,
            serverEngine = server,
            serverFormatter = PassThroughFormatter,
            wavEncoder = FakeWavEncoder,
            clock = clock,
            ids = SequentialIds(),
            localFormatter = PassThroughFormatter,
        )
    }

    private fun recording() = DictationSession().arm().startRecording()

    private fun take(useCase: DictateUseCase): DictationResult = useCase.dictate(recording(), oneSecond)

    @After
    fun clearInterruptFlag() {
        // The interrupt test sets the flag on purpose; clear it so no later
        // test on this thread inherits it.
        Thread.interrupted()
    }

    private fun assertPhoneAnswered(result: DictationResult, why: String, serverPathFailed: Boolean = true) {
        assertTrue("core: $why must be answered by the phone, got $result", result is DictationResult.Success)
        val t = (result as DictationResult.Success).transcription
        assertEquals("core: $why gives the phone's text", "phone words", t.text)
        assertEquals("core: $why is recorded as a phone transcript", TranscriptionSource.LOCAL, t.source)
        if (serverPathFailed) {
            assertTrue("core: $why sets serverPathFailed", t.serverPathFailed)
        } else {
            assertFalse("core: $why does not set serverPathFailed", t.serverPathFailed)
        }
    }

    private fun assertServerAnswered(result: DictationResult, why: String) {
        assertTrue("core: $why must be answered by the server, got $result", result is DictationResult.Success)
        val t = (result as DictationResult.Success).transcription
        assertEquals("core: $why gives the server's text", "server words", t.text)
        assertEquals("core: $why is recorded as a server transcript", TranscriptionSource.SERVER, t.source)
        assertFalse("core: $why does not set serverPathFailed", t.serverPathFailed)
    }

    /** Three failed Auto takes, five minutes apart: the stop. Leaves the clock at the third failure. */
    private fun stopAutoAfterThreeFailures(useCase: DictateUseCase) {
        take(useCase)
        clock.instant += 300_000L
        take(useCase)
        clock.instant += 300_000L
        take(useCase)
        assertEquals("core: setup: three failures make three server calls", 3, server.callCount)
    }

    @Test
    fun `the first failed auto attempt makes the next take skip the server`() {
        val useCase = backoffUseCase()

        assertPhoneAnswered(take(useCase), "the failed attempt")
        assertPhoneAnswered(take(useCase), "the take right after the failure")
        assertEquals("core: the server is called once and the next take skips it", 1, server.callCount)
    }

    @Test
    fun `during a skip the probe is never called`() {
        val useCase = backoffUseCase()

        assertPhoneAnswered(take(useCase), "the failed attempt")
        assertEquals("core: the probe is asked once, on the first take", 1, probe.callCount)
        assertPhoneAnswered(take(useCase), "a skipped take")
        assertPhoneAnswered(take(useCase), "a skipped take")
        assertEquals("core: skipped takes never ask the probe", 1, probe.callCount)
        assertEquals("core: skipped takes never call the server", 1, server.callCount)
    }

    @Test
    fun `the skip ends at exactly five minutes`() {
        val useCase = backoffUseCase()
        take(useCase)

        clock.instant += 299_999L
        assertPhoneAnswered(take(useCase), "a take 299999 ms after the failure")
        assertEquals("core: the server is still skipped one millisecond before five minutes", 1, server.callCount)

        clock.instant += 1L
        take(useCase)
        assertEquals("core: the server is tried at exactly five minutes", 2, server.callCount)
    }

    @Test
    fun `the second failure skips another five minutes`() {
        val useCase = backoffUseCase()
        take(useCase)

        clock.instant += 300_000L
        take(useCase)
        assertEquals("core: the server is tried at five minutes and fails", 2, server.callCount)

        clock.instant += 299_999L
        assertPhoneAnswered(take(useCase), "a take 299999 ms after the second failure")
        assertEquals("core: the second failure skips the server for five minutes", 2, server.callCount)

        clock.instant += 1L
        take(useCase)
        assertEquals("core: the server is tried again at five minutes after the second failure", 3, server.callCount)
    }

    @Test
    fun `the third failure stops auto for good`() {
        val useCase = backoffUseCase()
        stopAutoAfterThreeFailures(useCase)
        assertEquals("core: three failures ask the probe three times", 3, probe.callCount)

        clock.instant += 36_000_000L // ten hours
        assertPhoneAnswered(take(useCase), "a take ten hours after the third failure")
        assertEquals("core: the stop holds at any time, so the server is not called", 3, server.callCount)
        assertEquals("core: the probe is not asked after the stop", 3, probe.callCount)
    }

    @Test
    fun `a success in between resets the count`() {
        val useCase = backoffUseCase()
        take(useCase) // failure: count 1

        clock.instant += 300_000L
        serverFails = false
        assertServerAnswered(take(useCase), "the success in between") // count 0
        serverFails = true

        take(useCase) // failure: count 1
        clock.instant += 300_000L
        take(useCase) // tried and fails: count 2

        clock.instant += 300_000L
        assertPhoneAnswered(take(useCase), "the take after two failures since the reset")
        assertEquals("core: the reset lets the fifth take try the server", 5, server.callCount)
    }

    @Test
    fun `server mode is unaffected and its failures are not counted`() {
        val useCase = backoffUseCase()
        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.SERVER)

        repeat(3) {
            val result = take(useCase)
            assertTrue("core: a server mode failure stays a failure, got $result", result is DictationResult.Failure)
        }
        assertEquals("core: server mode calls the server on every take", 3, server.callCount)
        assertEquals("core: server mode never asks the probe", 0, probe.callCount)
        assertEquals("core: server mode never calls the phone", 0, phone.callCount)

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.AUTO)
        assertPhoneAnswered(take(useCase), "the auto take after server mode")
        assertEquals("core: auto tries the server, since server mode failures were not counted", 4, server.callCount)
    }

    @Test
    fun `local mode is unaffected`() {
        val useCase = backoffUseCase()
        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.LOCAL)

        repeat(3) {
            assertPhoneAnswered(take(useCase), "a local mode take", serverPathFailed = false)
        }
        assertEquals("core: local mode never calls the server", 0, server.callCount)
        assertEquals("core: local mode never asks the probe", 0, probe.callCount)

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.AUTO)
        assertPhoneAnswered(take(useCase), "the first auto failure")
        assertEquals("core: the local takes counted nothing, so the first auto take is tried", 1, server.callCount)

        clock.instant += 300_000L
        assertPhoneAnswered(take(useCase), "the second auto failure")
        assertEquals("core: the second auto take is tried too, so auto is not stopped", 2, server.callCount)
    }

    @Test
    fun `an interrupted attempt is not counted`() {
        val useCase = backoffUseCase()

        interruptNext = true
        val interrupted = take(useCase)
        assertTrue("core: an interrupted take stays a failure, got $interrupted", interrupted is DictationResult.Failure)
        assertEquals("core: the interrupted take calls the server once", 1, server.callCount)

        interruptNext = false
        Thread.interrupted() // the caller clears the flag, as a real caller does

        take(useCase) // tried: the interrupt was not a strike
        assertEquals("core: the take after the interrupt tries the server", 2, server.callCount)

        clock.instant += 300_000L
        take(useCase) // second failure after the interrupt
        assertEquals("core: the second failure after the interrupt is tried", 3, server.callCount)

        clock.instant += 300_000L
        take(useCase) // third failure after the interrupt: stop
        assertEquals("core: three failures after the interrupt are tried", 4, server.callCount)

        clock.instant += 36_000_000L // ten hours
        take(useCase)
        assertEquals("core: the stop holds, so the server is not called again", 4, server.callCount)
    }

    @Test
    fun `a probe that finds no server is not counted`() {
        val useCase = backoffUseCase()
        probe.reachable = false

        repeat(3) {
            assertPhoneAnswered(take(useCase), "a take when the probe finds no server")
        }
        assertEquals("core: no server found is no strike, so the server is never called", 0, server.callCount)

        probe.reachable = true
        take(useCase)
        assertEquals("core: the server is tried once the probe finds it", 1, server.callCount)
    }

    @Test
    fun `a skipped take is not counted`() {
        val useCase = backoffUseCase()
        take(useCase) // failure 1
        val failedAt = clock.instant

        repeat(5) {
            clock.instant += 59_999L
            assertPhoneAnswered(take(useCase), "a skipped take inside the window")
        }
        assertEquals("core: five skipped takes never reach the server", 1, server.callCount)

        clock.instant = failedAt + 300_000L
        take(useCase) // tried and fails: failure 2
        assertEquals("core: the server is tried at five minutes", 2, server.callCount)

        clock.instant += 300_000L
        take(useCase)
        assertEquals("core: skipped takes counted nothing, so the server is tried again", 3, server.callCount)
    }

    @Test
    fun `a clock stepped back ends the skip and keeps the count`() {
        val useCase = backoffUseCase()
        take(useCase) // failure 1

        clock.instant += 300_000L
        take(useCase) // failure 2

        clock.instant -= 3_600_000L // the clock steps back one hour
        take(useCase) // not skipped, so tried and fails: failure 3
        assertEquals("core: a backward step ends the skip, so the server is tried", 3, server.callCount)

        clock.instant += 300_000L
        assertPhoneAnswered(take(useCase), "the take after the third failure")
        assertEquals("core: the kept count stops auto, so the server is not tried", 3, server.callCount)
    }

    @Test
    fun `a clock stepped back never clears the stop`() {
        val useCase = backoffUseCase()
        stopAutoAfterThreeFailures(useCase)

        clock.instant -= 3_600_000L // the clock steps back one hour
        assertPhoneAnswered(take(useCase), "a take after the clock stepped back")
        assertEquals("core: the stop has no time term, so a backward step does not clear it", 3, server.callCount)
        assertEquals("core: the probe is not asked after the stop", 3, probe.callCount)
    }

    @Test
    fun `a server mode take clears the stop`() {
        val useCase = backoffUseCase()
        stopAutoAfterThreeFailures(useCase)

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.SERVER)
        val result = take(useCase)
        assertTrue("core: a server mode failure stays a failure, got $result", result is DictationResult.Failure)
        assertEquals("core: the server mode take calls the server", 4, server.callCount)

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.AUTO)
        assertPhoneAnswered(take(useCase), "the auto take after the server mode take")
        assertEquals("core: the server mode take cleared the stop, so auto tries the server", 5, server.callCount)
    }

    @Test
    fun `a local mode take clears the stop`() {
        val useCase = backoffUseCase()
        stopAutoAfterThreeFailures(useCase)

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.LOCAL)
        assertPhoneAnswered(take(useCase), "the local take", serverPathFailed = false)

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.AUTO)
        assertPhoneAnswered(take(useCase), "the auto take after the local take")
        assertEquals("core: the local take cleared the stop, so auto tries the server", 4, server.callCount)
    }

    @Test
    fun `a server mode success zeroes a partial count`() {
        val useCase = backoffUseCase()
        take(useCase) // failure: count 1

        clock.instant += 300_000L
        take(useCase) // failure: count 2

        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.SERVER)
        serverFails = false
        assertServerAnswered(take(useCase), "the server mode take") // count 0
        settingsStore.settings = settingsStore.settings.copy(mode = SttMode.AUTO)
        serverFails = true

        take(useCase) // failure: count 1
        clock.instant += 300_000L
        take(useCase) // tried and fails: count 2

        clock.instant += 300_000L
        assertPhoneAnswered(take(useCase), "the take after the zeroed count")
        assertEquals("core: the zeroed count lets this take try the server", 6, server.callCount)
    }

    @Test
    fun `a changed address list clears the stop`() {
        val useCase = backoffUseCase()
        stopAutoAfterThreeFailures(useCase)

        settingsStore.settings = settingsStore.settings.copy(serverUrl = "address-two", serverAddresses = listOf("address-two"))
        assertPhoneAnswered(take(useCase), "the auto take after the address list changed")
        assertEquals("core: a changed address list clears the stop, so the server is tried", 4, server.callCount)
    }

    @Test
    fun `the same address list keeps the stop`() {
        val useCase = backoffUseCase()
        stopAutoAfterThreeFailures(useCase)

        settingsStore.settings = settingsStore.settings.copy(serverAddresses = listOf("address-one"))
        assertPhoneAnswered(take(useCase), "the auto take after the same address list was saved again")
        assertEquals("core: the same address list keeps the stop", 3, server.callCount)
    }

    @Test
    fun `a probe whose invalidate throws still records the strike`() {
        val throwingProbe = object : ConnectivityProbe {
            override fun isServerReachable(): Boolean = true
            override fun invalidate() { throw RuntimeException("probe explode") }
        }
        val useCase = backoffUseCase(throwingProbe)
        stopAutoAfterThreeFailures(useCase)

        clock.instant += 36_000_000L // ten hours
        assertPhoneAnswered(take(useCase), "the take after the stop")
        assertEquals("core: the three strikes were recorded though invalidate threw", 3, server.callCount)
    }

    @Test
    fun `a failed attempt invalidates the probe once and a skipped take does not`() {
        val useCase = backoffUseCase()

        take(useCase) // tried and fails
        assertEquals("core: a failed auto attempt invalidates the probe once", 1, probe.invalidateCount)

        assertPhoneAnswered(take(useCase), "a skipped take")
        assertEquals("core: a skipped take does not invalidate the probe", 1, probe.invalidateCount)
    }

    // OLD RULE, PHONE WITH A MODEL: these existing tests are unchanged and keep the old rule.
    // "the first failed auto attempt makes the next take skip the server"
    // "the skip ends at exactly five minutes"
    // "the second failure skips another five minutes"
    // "the third failure stops auto for good"
    // "a success in between resets the count"
    // "a clock stepped back ends the skip and keeps the count"
    // The tests below cover a phone with no model, and a take whose phone attempt never ran.

    @Test
    fun `with no phone model a failed server attempt counts no strike and the retry reaches the server`() {
        phoneHasNoModel = true
        val useCase = backoffUseCase()

        val first = take(useCase)
        assertTrue("core: the server failure is returned when the phone has no model, got $first", first is DictationResult.Failure)
        assertEquals("core: the server is called once", 1, server.callCount)
        assertEquals("core: the phone is asked once and answers no model", 1, phone.callCount)

        val retry = take(useCase) // same instant: no strike was counted, so there is no skip
        assertTrue("core: the retry is a failure, got $retry", retry is DictationResult.Failure)
        assertEquals("core: the retry at the same instant reaches the server", 2, server.callCount)
        assertEquals("core: the retry asks the probe again", 2, probe.callCount)
    }

    @Test
    fun `with no phone model three failures in a row never stop auto`() {
        phoneHasNoModel = true
        val useCase = backoffUseCase()

        repeat(5) { index ->
            val result = take(useCase)
            assertTrue("core: a no-model take is a failure, got $result", result is DictationResult.Failure)
            assertEquals("core: no-model take ${index + 1} still reaches the server", index + 1, server.callCount)
            clock.instant += 300_000L
        }
    }

    @Test
    fun `a phone that answers no model clears the count so the next take dials the server`() {
        val useCase = backoffUseCase()
        assertPhoneAnswered(take(useCase), "the failed attempt, while the phone has a model") // strike 1
        assertEquals("core: setup: the first take called the server once", 1, server.callCount)

        phoneHasNoModel = true
        val skipped = take(useCase) // inside the skip the phone is the only attempt, and it answers no model
        assertTrue("core: a skipped take that the phone cannot answer is a failure, got $skipped", skipped is DictationResult.Failure)
        assertEquals("core: the skipped take never reaches the server", 1, server.callCount)

        take(useCase) // the no-model answer cleared the count, so this take dials the server
        assertEquals("core: the take after the no-model answer reaches the server", 2, server.callCount)
        assertEquals("core: the take after the no-model answer asks the probe", 2, probe.callCount)
    }

    @Test
    fun `a phone that answers no model after two strikes clears the count too`() {
        val useCase = backoffUseCase()
        assertPhoneAnswered(take(useCase), "the first failed attempt") // strike 1
        clock.instant += 300_000L
        assertPhoneAnswered(take(useCase), "the second failed attempt") // strike 2
        assertEquals("core: setup: the server was called twice", 2, server.callCount)

        phoneHasNoModel = true
        val skipped = take(useCase) // inside the second skip the phone answers no model
        assertTrue("core: the skipped take is a failure, got $skipped", skipped is DictationResult.Failure)
        assertEquals("core: the skipped take never reaches the server", 2, server.callCount)

        take(useCase) // the count was cleared, so this take dials the server
        assertEquals("core: the take after the no-model answer reaches the server", 3, server.callCount)
    }

    @Test
    fun `a take longer than the phone cap with no phone model counts no strike and the retry reaches the server`() {
        phoneHasNoModel = true
        val useCase = backoffUseCase(cap = { 0L })

        val first = take(useCase)
        assertTrue("core: the server failure is returned, got $first", first is DictationResult.Failure)
        assertEquals("core: the server is called once", 1, server.callCount)
        assertEquals("core: no time left means the phone is never called", 0, phone.callCount)

        take(useCase) // same instant: no strike was counted, so the server is tried again
        assertEquals("core: the retry reaches the server", 2, server.callCount)
    }

    @Test
    fun `a take longer than the phone cap counts no strike even when the phone has a model`() {
        val useCase = backoffUseCase(cap = { 0L })

        val first = take(useCase)
        assertTrue("core: the server failure is returned, got $first", first is DictationResult.Failure)
        assertEquals("core: the server is called once", 1, server.callCount)
        assertEquals("core: no time left means the phone is never called", 0, phone.callCount)

        take(useCase) // same instant: no strike was counted, so the server is tried again
        assertEquals("core: the retry reaches the server", 2, server.callCount)
    }
}
