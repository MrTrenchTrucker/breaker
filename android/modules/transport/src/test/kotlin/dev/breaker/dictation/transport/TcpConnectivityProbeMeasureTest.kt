package dev.breaker.dictation.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The measured answer the settings status reads: one per stored address, kept until it is measured again.
 *
 * The time-limited dial cache holds one slot per host and port, so one stored address cannot keep the answer of
 * another, and a dial that runs out of budget caches nothing.
 * [TcpConnectivityProbe.measureEntries] dials every stored address in order and records what each one did,
 * and [TcpConnectivityProbe.measuredAnswer] reads that record with no time window. These pins name each
 * property, so a regression names itself.
 *
 * No real DNS and no real sockets: the connector and the resolver are the module's doubles.
 */
class TcpConnectivityProbeMeasureTest : ProbePoolIsolation() {

    private val entry1 = "https://entry-1.invalid"
    private val entry2 = "https://entry-2.invalid"

    private fun probe(
        connector: RecordingConnector,
        clock: FakeClock = FakeClock(1_000L),
        entries: () -> List<String> = { listOf(entry1, entry2) },
    ) = TcpConnectivityProbe(
        serverUrlProvider = { "https://configured.invalid" },
        clock = clock,
        resolver = FakeHostResolver(),
        connector = connector,
        serverAddressProvider = entries,
    )

    @Test
    fun `before any measurement an address has no measured answer and nothing is dialled`() {
        val connector = RecordingConnector(script = listOf(ProbeOutcome.REFUSED))
        val probe = probe(connector)

        assertNull("nothing has tried entry 1, so there is no measured answer", probe.measuredAnswer(entry1))
        assertEquals("a read of the measured answer never dials", 0, connector.callCount)
    }

    @Test
    fun `measureEntries dials every stored address and records an answer for each one`() {
        val connector = RecordingConnector(script = listOf(ProbeOutcome.REFUSED, ProbeOutcome.CONNECTED))
        val probe = probe(connector)

        assertTrue("some entry answered, so the measurement says so", probe.measureEntries())
        assertEquals("both entries were dialled, not only the first answering one", 2, connector.callCount)
        assertEquals("entry 1 measured as not answering", false, probe.measuredAnswer(entry1))
        assertEquals("entry 2 measured as answering", true, probe.measuredAnswer(entry2))
    }

    @Test
    fun `a second stored address does not overwrite the answer of the first`() {
        val connector = RecordingConnector(script = listOf(ProbeOutcome.CONNECTED, ProbeOutcome.REFUSED))
        val probe = probe(connector)

        probe.measureEntries()

        assertEquals("entry 1 keeps its own answer after entry 2 is measured", true, probe.measuredAnswer(entry1))
        assertEquals("entry 2 keeps its own answer", false, probe.measuredAnswer(entry2))
        assertEquals("the time-limited cache also keeps both answers", true, probe.cachedAnswer(entry1))
    }

    @Test
    fun `a measured answer does not expire while time passes`() {
        val connector = RecordingConnector(script = listOf(ProbeOutcome.REFUSED, ProbeOutcome.CONNECTED))
        val clock = FakeClock(1_000L)
        val probe = probe(connector, clock)

        probe.measureEntries()
        clock.instant += 10 * 60_000L

        assertEquals("ten minutes later the measured answer is there", true, probe.measuredAnswer(entry2))
        assertEquals("and reading it did not dial again", 2, connector.callCount)
    }

    @Test
    fun `a measured answer changes only when the address is measured again`() {
        val connector = RecordingConnector(script = listOf(ProbeOutcome.REFUSED, ProbeOutcome.CONNECTED, ProbeOutcome.CONNECTED))
        val probe = probe(connector)

        probe.measureEntries()
        assertEquals(false, probe.measuredAnswer(entry1))

        probe.measureEntries()
        assertEquals("the second measurement replaces the first", true, probe.measuredAnswer(entry1))
    }

    @Test
    fun `an address that cannot be turned into a connection has no measured answer`() {
        val connector = RecordingConnector(script = listOf(ProbeOutcome.CONNECTED))
        val probe = probe(connector)

        assertNull("a text that is not an address is never measured", probe.measuredAnswer("not a valid address"))
    }
}
