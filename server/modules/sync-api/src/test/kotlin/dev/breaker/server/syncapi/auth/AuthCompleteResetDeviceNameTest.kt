package dev.breaker.server.syncapi.auth

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The optional device_name of POST /v1/auth/complete-reset. A name is checked as sent, the same rule as at
 * sign-in, and stored trimmed on the session the reset completion makes. A bad name is a 400 before any code
 * is checked, so the code is not spent. A wrong code ignores the name.
 */
internal class AuthCompleteResetDeviceNameTest : ResetRouteTestBase() {

    /** The body of a completion with one more member before the closing brace. */
    private fun withMember(body: String, member: String): String = body.removeSuffix("}") + ",$member}"

    /** How many session rows the account has, live or not. */
    private fun sessionRows(accountId: Long): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count(*) FROM tokens WHERE account_id = ? AND kind = 'session'").use { statement ->
                statement.setLong(1, accountId)
                statement.executeQuery().use { rows ->
                    check(rows.next()) { "sync-api test: no count row" }
                    rows.getLong(1)
                }
            }
        }
    }

    /** The device_name of the newest session row of the account; NULL reads as null. */
    private fun newestSessionName(accountId: Long): String? = runBlocking {
        temp.db.transaction<String?> { connection ->
            connection.prepareStatement(
                "SELECT device_name FROM tokens WHERE account_id = ? AND kind = 'session' ORDER BY id DESC LIMIT 1",
            ).use { statement ->
                statement.setLong(1, accountId)
                statement.executeQuery().use { rows ->
                    check(rows.next()) { "sync-api test: no session row" }
                    rows.getString(1)
                }
            }
        }
    }

    @Test
    fun `a complete reset stores the device name on the session it makes`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val reply = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"Pixel 8\""))
        assertEquals("sync-api: completion status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: the name on the new session", "Pixel 8", newestSessionName(alice))
    }

    @Test
    fun `a complete reset without a device name stores NULL`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        assertEquals("sync-api: completion status", HttpStatusCode.OK, postComplete("Alice", code).status)
        assertEquals("sync-api: NULL name", null, newestSessionName(alice))
    }

    @Test
    fun `a complete reset with a null device name stores NULL and answers 200`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val reply = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":null"))
        assertEquals("sync-api: completion status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: NULL name", null, newestSessionName(alice))
    }

    @Test
    fun `a complete reset refuses a 65 code point name with 400 and the code is kept for a retry`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"${"a".repeat(65)}\""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset refuses a control character with 400 and the code is kept for a retry`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"Pixel\\u00018\""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset refuses a number as device name with 400`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":5"))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset with a wrong code ignores the device name`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val wrong = "A".repeat(43)
        assertFalse("sync-api: the test code is not the real one", wrong == code)
        val reply = postTo(completePath, null, withMember(completeBody("Alice", wrong), "\"device_name\":\"Pixel 8\""))
        assertEquals("sync-api: wrong code status", HttpStatusCode.Unauthorized, reply.status)
        assertEquals("sync-api: the wrong code gives the one refusal body", refusedBody, reply.body)
        assertTrue("sync-api: the code of the real reset is kept", codeRows(alice) == 1L)
    }

    @Test
    fun `a complete reset refuses a blank device name with 400 and the code is kept for a retry`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"   \""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset stores the trimmed device name`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val reply = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"  Pixel 8  \""))
        assertEquals("sync-api: completion status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: the trimmed name on the new session", "Pixel 8", newestSessionName(alice))
    }

    @Test
    fun `a complete reset accepts 64 raw code points with a space at each edge and stores the trimmed name`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val name = "a".repeat(62)
        val reply = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\" $name \""))
        assertEquals("sync-api: completion status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: the trimmed name stored", name, newestSessionName(alice))
    }

    @Test
    fun `a complete reset refuses 65 raw code points with a space at one edge and keeps the code`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val name = " " + "a".repeat(64)
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"$name\""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset refuses 1000 leading spaces before a name and keeps the code`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val name = " ".repeat(1000) + "Pixel"
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"$name\""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset refuses a leading unit separator and keeps the code`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"\\u001fPixel\""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }

    @Test
    fun `a complete reset refuses a trailing unit separator and keeps the code`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        val code = resetAs(adminText, "ALICE")
        val refused = postTo(completePath, null, withMember(completeBody("Alice", code), "\"device_name\":\"Pixel\\u001f\""))
        assertEquals("sync-api: refused status", HttpStatusCode.BadRequest, refused.status)
        assertEquals("sync-api: no session row", 0L, sessionRows(alice))
        assertEquals("sync-api: the code is not spent", HttpStatusCode.OK, postComplete("Alice", code).status)
    }
}
