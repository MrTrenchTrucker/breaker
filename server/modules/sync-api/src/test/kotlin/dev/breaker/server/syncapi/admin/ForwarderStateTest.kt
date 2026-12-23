package dev.breaker.server.syncapi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The pure parts of the forwarder check: the URL of the check, the mapping of the answer, and the route body. */
internal class ForwarderStateTest {

    private val healthUrl = "https://whisper.example/health"

    @Test
    fun `a 200 answer with the reachable body is reachable`() {
        assertEquals(ForwarderState.REACHABLE, forwarderStateOf(200, """{"forwarder":"reachable"}"""))
    }

    @Test
    fun `a 200 answer with the key refused body is key refused`() {
        assertEquals(ForwarderState.KEY_REFUSED, forwarderStateOf(200, """{"forwarder":"key_refused"}"""))
    }

    @Test
    fun `a 200 answer with any other body is not reachable`() {
        assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(200, """{"forwarder":"something"}"""))
        assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(200, ""))
    }

    @Test
    fun `a 503 answer is not reachable even when its body says reachable`() {
        assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(503, """{"forwarder":"reachable"}"""))
    }

    @Test
    fun `a 401 or 404 status line is not reachable and is not key refused`() {
        assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(401, """{"forwarder":"key_refused"}"""))
        assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(404, """{"forwarder":"reachable"}"""))
    }

    @Test
    fun `the check URL is the health URL with forwarder appended`() {
        assertEquals("$healthUrl/forwarder", forwarderHealthUrl(healthUrl))
    }

    @Test
    fun `a trailing slash on the health URL is trimmed before forwarder is appended`() {
        assertEquals("$healthUrl/forwarder", forwarderHealthUrl("$healthUrl/"))
    }

    @Test
    fun `a URL that is not a health path gives no check URL`() {
        assertNull(forwarderHealthUrl("https://whisper.example/status"))
        assertNull(forwarderHealthUrl("https://whisper.example/"))
    }

    @Test
    fun `a blank health URL gives no check URL`() {
        assertNull(forwarderHealthUrl(""))
        assertNull(forwarderHealthUrl("   "))
    }

    @Test
    fun `each state has its own route body and only key refused adds the state word`() {
        assertEquals("""{"reachable":true}""", testServiceBody(ForwarderState.REACHABLE))
        assertEquals("""{"reachable":false,"state":"key_refused"}""", testServiceBody(ForwarderState.KEY_REFUSED))
        assertEquals("""{"reachable":false}""", testServiceBody(ForwarderState.NOT_REACHABLE))
    }
}
