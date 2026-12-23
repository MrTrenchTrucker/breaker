package dev.breaker.dictation.auth.client

import dev.breaker.dictation.auth.client.DeviceListFixtures.listText
import dev.breaker.dictation.auth.client.DeviceListFixtures.quoted
import dev.breaker.dictation.auth.client.DeviceListFixtures.rowText
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * signOutDevice() and signOutOthers(): one DELETE per device, with the stored bearer as the only
 * header and no body. Null means nothing was sent. The vault is never cleared by either call.
 */
class DeviceSignOutTest {
    private val devicesPrefix = "https://box.example/v1/auth/devices/"

    private fun threeRows(): String = listText(
        listOf(
            rowText(id = "4", name = quoted("Pixel 8"), current = "false"),
            rowText(id = "5", name = quoted("This phone"), current = "true"),
            rowText(id = "9", name = quoted("Tablet"), current = "false"),
        ),
    )

    @Test
    fun `a 204 answer is true and the request is a DELETE to the device path with the bearer as its only header`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(204)
        assertEquals(true, rig.service().signOutDevice(9L))
        val request = rig.http.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals(devicesPrefix + "9", request.url)
        assertEquals(listOf("Authorization" to "Bearer tok-out"), request.headers)
        assertNull(request.body)
    }

    @Test
    fun `signing one device out leaves the stored session in the vault`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(204)
        rig.service().signOutDevice(9L)
        assertEquals(ADA_RECORD, rig.vault.stored)
        assertTrue(rig.vault.calls.none { it == "save" || it == "clear" })
    }

    @Test
    fun `a 404 answer is false and not a failure`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(404)
        assertEquals(false, rig.service().signOutDevice(9L))
    }

    @Test
    fun `a 401 answer is bad credentials`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(401)
        val thrown = org.junit.Assert.assertThrows(AuthFailure::class.java) { rig.service().signOutDevice(9L) }
        assertEquals(AuthFailureReason.BAD_CREDENTIALS, thrown.reason)
    }

    @Test
    fun `a 503 answer is a server error`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(503)
        val thrown = org.junit.Assert.assertThrows(AuthFailure::class.java) { rig.service().signOutDevice(9L) }
        assertEquals(AuthFailureReason.SERVER_ERROR, thrown.reason)
    }

    @Test
    fun `a 403 answer is a server error`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(403)
        val thrown = org.junit.Assert.assertThrows(AuthFailure::class.java) { rig.service().signOutDevice(9L) }
        assertEquals(AuthFailureReason.SERVER_ERROR, thrown.reason)
    }

    @Test
    fun `a network failure answers a server unreachable error`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.failWith(IOException("fake connection refused"))
        val thrown = org.junit.Assert.assertThrows(AuthFailure::class.java) { rig.service().signOutDevice(9L) }
        assertEquals(AuthFailureReason.SERVER_UNREACHABLE, thrown.reason)
    }

    @Test
    fun `no stored session gives null for one device and for the others, and sends nothing`() {
        val rig = Rig()
        assertNull(rig.service().signOutDevice(9L))
        assertNull(rig.service().signOutOthers())
        assertEquals(0, rig.http.requests.size)
    }

    @Test
    fun `a stored address that is not configured gives null and sends no request`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.base = "https://other.example"
        rig.http.answer(204)
        assertNull(rig.service().signOutDevice(9L))
        assertEquals(0, rig.http.requests.size)
    }

    @Test
    fun `signOutOthers with three rows sends exactly two DELETEs, none for the current id, and counts 2`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(200, threeRows())
        rig.http.answer(204)
        rig.http.answer(204)
        rig.http.answer(204)
        assertEquals(2, rig.service().signOutOthers())
        assertEquals(3, rig.http.requests.size)
        assertEquals("GET", rig.http.requests[0].method)
        assertEquals("DELETE", rig.http.requests[1].method)
        assertEquals(devicesPrefix + "4", rig.http.requests[1].url)
        assertEquals("DELETE", rig.http.requests[2].method)
        assertEquals(devicesPrefix + "9", rig.http.requests[2].url)
        assertTrue(rig.http.requests.none { it.url == devicesPrefix + "5" })
    }

    @Test
    fun `signOutOthers signs out every other device when one row has a null created_at`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        val rows = listOf(
            rowText(id = "4", current = "false", createdAt = "null"),
            rowText(id = "5", current = "true"),
            rowText(id = "9", current = "false"),
        )
        rig.http.answer(200, listText(rows))
        rig.http.answer(204)
        rig.http.answer(204)
        assertEquals(2, rig.service().signOutOthers())
        assertEquals(
            listOf(devicesPrefix + "4", devicesPrefix + "9"),
            rig.http.requests.filter { it.method == "DELETE" }.map { it.url },
        )
    }

    @Test
    fun `a 404 on one row counts that row as gone and the calls go on`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(200, threeRows())
        rig.http.answer(404)
        rig.http.answer(204)
        assertEquals(2, rig.service().signOutOthers())
        assertEquals(3, rig.http.requests.size)
        assertEquals(devicesPrefix + "9", rig.http.requests[2].url)
    }

    @Test
    fun `a 503 on the first other row stops the calls, throws, and the second row is not sent`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(200, threeRows())
        rig.http.answer(503)
        rig.http.answer(204)
        val thrown = org.junit.Assert.assertThrows(AuthFailure::class.java) { rig.service().signOutOthers() }
        assertEquals(AuthFailureReason.SERVER_ERROR, thrown.reason)
        assertEquals(2, rig.http.requests.size)
    }

    @Test
    fun `no request of the others calls goes to the sign-out-all path`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(200, threeRows())
        rig.http.answer(204)
        rig.http.answer(204)
        rig.service().signOutOthers()
        assertTrue(rig.http.requests.none { it.url.contains("sign-out-all") })
        assertTrue(rig.http.requests.none { it.method == "POST" })
        assertEquals(2, rig.http.requests.count { it.method == "DELETE" && it.url.startsWith(devicesPrefix) })
    }

    @Test
    fun `a list of only the current row sends no DELETE and counts 0`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(200, listText(listOf(rowText(id = "5", current = "true"))))
        assertEquals(0, rig.service().signOutOthers())
        assertEquals(1, rig.http.requests.size)
        assertEquals("GET", rig.http.requests.single().method)
    }

    @Test
    fun `the sign-out calls never clear the vault`() {
        val rig = Rig()
        rig.vault.stored = ADA_RECORD
        rig.http.answer(200, threeRows())
        rig.http.answer(204)
        rig.http.answer(204)
        rig.service().signOutOthers()
        assertEquals(ADA_RECORD, rig.vault.stored)
        assertTrue(rig.vault.calls.none { it == "save" || it == "clear" })
    }
}
