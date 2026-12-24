package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the rule of the record gate for a take with no phone model outside Local mode: it may start only when
 * the server answered "up" inside the probe's time to live AND the user is signed in; otherwise the tap is
 * refused up front with the no-model sentence and asks for a fresh check. With a phone model and in Local
 * mode nothing changes.
 */
internal class RecordReadinessRecentServerTest {
    private var model = false
    private var mode = SttMode.AUTO
    private var address = true
    private var serverUp = false
    private var signedIn = true
    private var refreshes = 0

    private fun gate() = RecordReady(
        model = object : ModelReady { override fun isReady(): Boolean = model },
        mode = { mode },
        serverAddressSet = { address },
        serverAnsweredUp = { serverUp },
        signedIn = { signedIn },
        onRefused = { refreshes++ },
    )

    @Test
    fun `a no-model take with an unknown or stale or down server answer is refused in auto and server mode`() {
        for (m in listOf(SttMode.AUTO, SttMode.SERVER)) {
            mode = m; refreshes = 0; serverUp = false
            assertEquals("app: $m with no model and no recent up answer must refuse", ModelSentences.NO_MODEL, gate().refusal())
            assertEquals("app: the refusal asks for a fresh check once in $m", 1, refreshes)
            assertFalse("app: isReady must agree with the refusal in $m", gate().isReady())
        }
    }

    @Test
    fun `a no-model take with the server up and nobody signed in is refused`() {
        for (m in listOf(SttMode.AUTO, SttMode.SERVER)) {
            mode = m; serverUp = true; signedIn = false
            assertEquals("app: $m with no model and no session must refuse", ModelSentences.NO_MODEL, gate().refusal())
        }
    }

    @Test
    fun `a no-model take with the server up and a signed-in user starts in auto and server mode`() {
        for (m in listOf(SttMode.AUTO, SttMode.SERVER)) {
            mode = m; refreshes = 0; serverUp = true; signedIn = true
            assertNull("app: $m with no model, a recent up answer and a session must start", gate().refusal())
            assertTrue(gate().isReady())
            assertEquals("app: a take that starts asks for no fresh check", 0, refreshes)
        }
    }

    @Test
    fun `local mode is unchanged with and without the model`() {
        mode = SttMode.LOCAL; serverUp = true; signedIn = true
        assertEquals("app: Local mode with no model refuses even when the server is up (N8)", ModelSentences.NO_MODEL, gate().refusal())
        model = true; address = false; serverUp = false; signedIn = false
        assertNull("app: Local mode with the model starts whatever the server and the session say", gate().refusal())
    }

    @Test
    fun `a take with a phone model starts whatever the server and the session say`() {
        model = true; serverUp = false; signedIn = false
        for (m in listOf(SttMode.AUTO, SttMode.SERVER)) {
            mode = m
            assertNull("app: $m with the phone model must start", gate().refusal())
        }
    }

    @Test
    fun `server mode with no address says the address sentence and asks for no fresh check`() {
        mode = SttMode.SERVER; address = false; serverUp = true; signedIn = true
        assertEquals("app: no address is the address sentence", ModelSentences.NO_SERVER_ADDRESS, gate().refusal())
        assertEquals("app: no address, nothing to check", 0, refreshes)
    }

    @Test
    fun `with no phone model a failed take is kept outside local mode, and in auto mode a phone model ends that`() {
        mode = SttMode.AUTO
        assertTrue("app: Auto with no model keeps a failed take", gate().keepsFailedServerTake())
        mode = SttMode.SERVER
        assertTrue("app: Server with no model keeps a failed take", gate().keepsFailedServerTake())
        mode = SttMode.LOCAL
        assertFalse("app: Local mode never keeps (a Local take never reaches the server)", gate().keepsFailedServerTake())
        mode = SttMode.AUTO; model = true
        assertFalse("app: a phone model means the phone can take over: nothing is kept", gate().keepsFailedServerTake())
    }
}
