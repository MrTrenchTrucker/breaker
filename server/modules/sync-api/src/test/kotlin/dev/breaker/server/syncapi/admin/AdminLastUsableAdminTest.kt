package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.UsernameRules
import dev.breaker.server.syncapi.auth.ResetRouteTestBase
import dev.breaker.server.syncapi.db.TestDatabases
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

// A usable admin is an admin account that is not waiting for a reset. The last usable admin cannot reset
// its own account, and no demotion may leave zero usable admins.
internal class AdminLastUsableAdminTest : ResetRouteTestBase() {

    private val lastAdminResetBody =
        """{"error":"conflict","message":"The last admin cannot reset their own account"}"""
    private val lastAdminDemoteBody = """{"error":"conflict","message":"The last admin cannot be demoted"}"""

    private fun makeAdmin(name: String, seed: Int): Long {
        val id = register(name, seed)
        runBlocking { accountStore.setAdminRole(UsernameRules.fold(name), true) }
        return id
    }

    private fun roleOf(accountId: Long): String = runBlocking {
        temp.db.transaction { connection ->
            TestDatabases.strings(connection, "SELECT role FROM accounts WHERE id = $accountId").single()
        }
    }

    private fun demote(bearer: String, name: String) =
        postTo("/v1/admin/roles", bearer, """{"username":"$name","admin":false}""")

    @Test
    fun `the only usable admin resetting its own account gets 409 while another admin waits for a reset`() {
        val adminText = startAdmin()
        val bob = makeAdmin("Bob", 3)
        resetAs(adminText, "Bob")
        assertEquals("sync-api: Bob waits for a reset", 1L, pendingFlag(bob))
        val before = stateOf(adminId)
        assertAnswer("self reset as the only usable admin", postReset(adminText, nameBody("root")), HttpStatusCode.Conflict, lastAdminResetBody)
        assertEquals("sync-api: the refused self reset changed the admin account", before, stateOf(adminId))
        assertEquals("sync-api: the refused self reset marked the admin pending", 0L, pendingFlag(adminId))
        assertEquals("sync-api: the refused self reset wrote a code", 0L, codeRows(adminId))
    }

    @Test
    fun `the admin resetting its own account gets the code while a third usable admin remains`() {
        val adminText = startAdmin()
        makeAdmin("Bob", 3)
        makeAdmin("Carol", 4)
        resetAs(adminText, "Bob")
        resetAs(adminText, "root")
        assertEquals("sync-api: pending mark of the admin", 1L, pendingFlag(adminId))
    }

    @Test
    fun `the admin resetting its own account gets the code once the other admin completes its reset`() {
        val adminText = startAdmin()
        val bob = makeAdmin("Bob", 3)
        val bobCode = resetAs(adminText, "Bob")
        assertEquals("sync-api: Bob completes its reset", HttpStatusCode.OK, postComplete("Bob", bobCode).status)
        assertEquals("sync-api: Bob is not pending after completion", 0L, pendingFlag(bob))
        resetAs(adminText, "root")
        assertEquals("sync-api: pending mark of the admin", 1L, pendingFlag(adminId))
    }

    @Test
    fun `an admin agent token of the only usable admin resetting that admin gets 409`() {
        val adminText = startAdmin()
        makeAdmin("Bob", 3)
        resetAs(adminText, "Bob")
        val agent = adminAgentText(adminId)
        val before = stateOf(adminId)
        assertAnswer("agent self reset as the only usable admin", postReset(agent, nameBody("ROOT")), HttpStatusCode.Conflict, lastAdminResetBody)
        assertEquals("sync-api: the refused agent self reset changed the admin account", before, stateOf(adminId))
    }

    @Test
    fun `the admin demotes a pending admin while the admin itself stays a usable admin`() {
        val adminText = startAdmin()
        val bob = makeAdmin("Bob", 3)
        resetAs(adminText, "Bob")
        assertAnswer("demote the pending admin", demote(adminText, "Bob"), HttpStatusCode.OK, """{"username":"Bob","role":"user"}""")
        assertEquals("sync-api: Bob is a user", "user", roleOf(bob))
        assertEquals("sync-api: root is an admin", "admin", roleOf(adminId))
        assertEquals("sync-api: root is not pending", 0L, pendingFlag(adminId))
    }

    @Test
    fun `the only usable admin cannot demote itself while another admin waits for a reset`() {
        val adminText = startAdmin()
        makeAdmin("Bob", 3)
        resetAs(adminText, "Bob")
        assertAnswer("self demotion as the only usable admin", demote(adminText, "root"), HttpStatusCode.Conflict, lastAdminDemoteBody)
        assertEquals("sync-api: root is an admin", "admin", roleOf(adminId))
    }
}
