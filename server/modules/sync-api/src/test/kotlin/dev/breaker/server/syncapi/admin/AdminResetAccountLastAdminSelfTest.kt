package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.UsernameRules
import dev.breaker.server.syncapi.auth.ResetRouteTestBase
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class AdminResetAccountLastAdminSelfTest : ResetRouteTestBase() {

    // The 409 body for a last admin who would reset their own account: the same error as a last-admin demotion.
    private val lastAdminResetBody =
        """{"error":"conflict","message":"The last admin cannot reset their own account"}"""

    private fun makeAdmin(name: String, seed: Int): Long {
        val id = register(name, seed)
        runBlocking { accountStore.setAdminRole(UsernameRules.fold(name), true) }
        return id
    }

    @Test
    fun `the last admin resetting their own account gets 409 with the last admin body and nothing changes`() {
        val adminText = startAdmin()
        val before = stateOf(adminId)
        assertAnswer("self reset as last admin", postReset(adminText, nameBody("root")), HttpStatusCode.Conflict, lastAdminResetBody)
        assertEquals("sync-api: the refused self reset changed the admin account", before, stateOf(adminId))
        assertEquals("sync-api: the refused self reset marked the admin pending", 0L, pendingFlag(adminId))
        assertEquals("sync-api: the refused self reset wrote a code", 0L, codeRows(adminId))
    }

    @Test
    fun `the last admin resetting their own account by an agent token gets the same 409`() {
        startAdmin()
        val agent = adminAgentText(adminId)
        assertAnswer("agent self reset as last admin", postReset(agent, nameBody("ROOT")), HttpStatusCode.Conflict, lastAdminResetBody)
        assertEquals("sync-api: the refused agent self reset marked the admin pending", 0L, pendingFlag(adminId))
    }

    @Test
    fun `an admin resetting their own account while another admin remains gets the code`() {
        val adminText = startAdmin()
        makeAdmin("Bob", 3)
        val code = resetAs(adminText, "root")
        assertTrue("sync-api: the code alphabet", code.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertEquals("sync-api: pending mark of the admin", 1L, pendingFlag(adminId))
    }

    @Test
    fun `the last admin resets another account and gets the code`() {
        val adminText = startAdmin()
        val alice = register("Alice", 2)
        resetAs(adminText, "Alice")
        assertEquals("sync-api: pending mark of Alice", 1L, pendingFlag(alice))
        assertEquals("sync-api: pending mark of the admin", 0L, pendingFlag(adminId))
    }
}
