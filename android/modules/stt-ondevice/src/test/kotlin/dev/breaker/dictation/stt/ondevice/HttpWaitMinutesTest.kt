package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertEquals
import org.junit.Test

/** How long the phone is told to wait by a source that takes no more requests. */
class HttpWaitMinutesTest {

    private val nowMillis = 1_700_000_000_500L
    private val nowSeconds = 1_700_000_000L

    private fun gitHub(remaining: String?, reset: String?, retryAfter: String? = null): Int =
        gitHubWaitMinutes(reply(403, rateLimitRemaining = remaining, rateLimitReset = reset, retryAfter = retryAfter), nowMillis)

    @Test
    fun `GitHub with no requests left names the minutes to its reset, rounded up and at least one`() {
        val cases = listOf(-500L to 1, 0L to 1, 1L to 1, 60L to 1, 61L to 2, 120L to 2, 121L to 3, 3600L to 60)
        for ((ahead, minutes) in cases) {
            assertEquals("a reset $ahead seconds ahead", minutes, gitHub("0", (nowSeconds + ahead).toString()))
        }
        assertEquals("the reset wins over Retry-After", 3, gitHub("0", (nowSeconds + 121).toString(), retryAfter = "600"))
    }

    @Test
    fun `GitHub with requests left names the minutes of Retry-After`() {
        val far = (nowSeconds + 3000).toString()
        assertEquals("requests are left, so the reset does not count", 2, gitHub("12", far, retryAfter = "61"))
        assertEquals("no remaining header", 1, gitHub(null, far, retryAfter = "60"))
        assertEquals("no requests left and no reset", 10, gitHub("0", null, retryAfter = "600"))
        assertEquals("no requests left and a garbled reset", 10, gitHub("0", "soon", retryAfter = "600"))
    }

    @Test
    fun `GitHub that names no usable time means one hour`() {
        assertEquals("no header at all", 60, gitHub(null, null))
        for (text in listOf("", "Tue, 01 Dec 2026 10:00:00 GMT", "-5", "+5", "1.5", "9".repeat(30))) {
            assertEquals("Retry-After '$text'", 60, gitHub(null, null, retryAfter = text))
        }
    }

    @Test
    fun `the server names the minutes of Retry-After, one when it is no whole number`() {
        val cases = mapOf("0" to 1, "1" to 1, "60" to 1, "61" to 2, " 120 " to 2, "121" to 3, null to 1, "soon" to 1, "-90" to 1, "90.5" to 1)
        for ((text, minutes) in cases) {
            assertEquals("Retry-After '$text'", minutes, serverWaitMinutes(reply(429, retryAfter = text)))
        }
    }

    @Test
    fun `no wait longer than one hour is told`() {
        for (seconds in listOf("3601", "86400", Long.MAX_VALUE.toString())) {
            assertEquals("server, Retry-After $seconds", 60, serverWaitMinutes(reply(429, retryAfter = seconds)))
            assertEquals("GitHub, Retry-After $seconds", 60, gitHub(null, null, retryAfter = seconds))
        }
        assertEquals("a reset far ahead of the phone's clock", 60, gitHub("0", (nowSeconds + 86_400).toString()))
        assertEquals("the largest reset", 60, gitHub("0", Long.MAX_VALUE.toString()))
    }
}
