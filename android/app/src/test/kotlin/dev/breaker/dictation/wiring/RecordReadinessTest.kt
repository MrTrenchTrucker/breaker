package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the record gate: Local mode needs the phone model (N8, unchanged); Server and Auto mode
 * with no phone model need an address, a server that answered "up" inside the probe's time to live, and a
 * signed-in user (see `RecordReadinessRecentServerTest`). A provider that throws answers on the safe side,
 * and a refusal with no model asks for a fresh check.
 */
internal class RecordReadinessTest {
    private var model = false
    private var mode = SttMode.AUTO
    private var address = true
    private var serverUp = false
    private var signedIn = true
    private var refreshes = 0
    private var modelThrows = false
    private var modeThrows = false
    private var addressThrows = false
    private var upThrows = false
    private var signedInThrows = false

    private fun gate() = RecordReady(
        model = object : ModelReady {
            override fun isReady(): Boolean = if (modelThrows) throw IllegalStateException("store") else model
        },
        mode = { if (modeThrows) throw IllegalStateException("settings") else mode },
        serverAddressSet = { if (addressThrows) throw IllegalStateException("settings") else address },
        serverAnsweredUp = { if (upThrows) throw IllegalStateException("probe") else serverUp },
        signedIn = { if (signedInThrows) throw IllegalStateException("session") else signedIn },
        onRefused = { refreshes++ },
    )

    @Test
    fun `local mode with no model refuses with the model sentence`() {
        mode = SttMode.LOCAL
        assertEquals("app: Local mode with no model must refuse", ModelSentences.NO_MODEL, gate().refusal())
        assertFalse(gate().isReady())
    }

    @Test
    fun `local mode with a model records, even with no server`() {
        mode = SttMode.LOCAL; model = true; address = false
        assertNull("app: Local mode with a model must record", gate().refusal())
        assertTrue(gate().isReady())
    }

    @Test
    fun `local mode with no model refuses even when a server is up`() {
        mode = SttMode.LOCAL; address = true; serverUp = true
        assertEquals("app: Local mode must never record without the phone model (N8)", ModelSentences.NO_MODEL, gate().refusal())
    }

    @Test
    fun `server mode with no model, a recent up answer and a signed-in user records`() {
        mode = SttMode.SERVER; serverUp = true
        assertNull("app: Server mode with no model records only when the server answered up and the user is signed in", gate().refusal())
    }

    @Test
    fun `server mode with no model refuses when the last check found the server down`() {
        mode = SttMode.SERVER; serverUp = false
        assertEquals("app: Server mode with no model must refuse up front when the server is not known up", ModelSentences.NO_MODEL, gate().refusal())
    }

    @Test
    fun `server mode with no address refuses with the address sentence`() {
        mode = SttMode.SERVER; address = false; model = true
        assertEquals("app: Server mode with no address must ask for the address", ModelSentences.NO_SERVER_ADDRESS, gate().refusal())
    }

    @Test
    fun `auto mode with no model refuses when the server was not seen up`() {
        assertEquals("app: Auto with no model and an unknown server answer must refuse", ModelSentences.NO_MODEL, gate().refusal())
        assertEquals("app: the refusal asks for a fresh check once", 1, refreshes)
    }

    @Test
    fun `auto mode with no model refuses when the server was seen down, and asks for a fresh check`() {
        serverUp = false
        assertEquals("app: Auto with the server seen down and no model must refuse", ModelSentences.NO_MODEL, gate().refusal())
        assertEquals("app: an Auto refusal asks for a fresh check once", 1, refreshes)
    }

    @Test
    fun `auto mode with no model and no address refuses`() {
        address = false
        assertEquals(ModelSentences.NO_MODEL, gate().refusal())
    }

    @Test
    fun `auto mode with a model records whatever the server does`() {
        model = true; address = false; serverUp = false
        assertNull(gate().refusal())
    }

    @Test
    fun `a model reader that throws counts as no model`() {
        mode = SttMode.LOCAL; modelThrows = true
        assertEquals(ModelSentences.NO_MODEL, gate().refusal())
    }

    @Test
    fun `a mode reader that throws counts as Local mode`() {
        modeThrows = true
        assertEquals("app: an unreadable mode must take the Local rule", ModelSentences.NO_MODEL, gate().refusal())
        model = true
        assertNull(gate().refusal())
    }

    @Test
    fun `an address reader that throws counts as no address, and an up reader that throws as not up`() {
        mode = SttMode.SERVER; addressThrows = true
        assertEquals(ModelSentences.NO_SERVER_ADDRESS, gate().refusal())
        mode = SttMode.AUTO; addressThrows = false; serverUp = true; upThrows = true
        assertEquals(ModelSentences.NO_MODEL, gate().refusal())
        upThrows = false; signedInThrows = true
        assertEquals("app: a session reader that throws counts as not signed in", ModelSentences.NO_MODEL, gate().refusal())
    }

    @Test
    fun `a refresh that throws does not reach the caller`() {
        val g = RecordReady(
            model = object : ModelReady { override fun isReady(): Boolean = false },
            mode = { SttMode.AUTO },
            serverAddressSet = { true },
            serverAnsweredUp = { false },
            signedIn = { true },
            onRefused = { throw IllegalStateException("no background") },
        )
        assertEquals(ModelSentences.NO_MODEL, g.refusal())
    }

    @Test
    fun `no phone model in auto is true only in Auto mode with no model`() {
        assertTrue(gate().noPhoneModelInAuto())
        model = true
        assertFalse(gate().noPhoneModelInAuto())
        model = false; mode = SttMode.SERVER
        assertFalse(gate().noPhoneModelInAuto())
        mode = SttMode.LOCAL
        assertFalse(gate().noPhoneModelInAuto())
    }

    @Test
    fun `the default refusal of a plain model check is the model sentence`() {
        val plain = object : ModelReady { override fun isReady(): Boolean = false }
        assertEquals(ModelSentences.NO_MODEL, plain.refusal())
        val ready = object : ModelReady { override fun isReady(): Boolean = true }
        assertNull(ready.refusal())
    }
}
